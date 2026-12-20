#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""按 AI_INTEGRATION.md 驱动 debug-bridge 的 UI 自动化客户端（契约自发现/断言/场景报告）。

toolbox-script
format: v1
name: ui-agent
summary: AI 客户端：按 AI_INTEGRATION.md 驱动 debug-bridge 的 UI 自动化（契约自发现/断言/场景报告）
trigger: manual
platform: any
alias: uia
self-test: --self-test
"""

import argparse
import base64
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

DEFAULT_PACKAGE = "com.zzh.goodhub"
TOKEN_FILE = "/data/data/{pkg}/files/debug-bridge/session.json"
DISCOVERY_RE = re.compile(
    r"listening on 127\.0\.0\.1:(\d+).*?token=(\S+)", re.IGNORECASE
)
TERMINAL = {"COMPLETED", "FAILED", "CANCELLED"}
HTTP_TIMEOUT = 8.0


class BridgeError(Exception):
    """客户端侧故障（建连/发现/协议）；与场景断言失败区分。"""


# ---------------------------------------------------------------------------
# 建连与 HTTP 通道（AI_INTEGRATION.md §1/§2/§7 步 1-2）
# ---------------------------------------------------------------------------

def find_adb():
    adb = shutil.which("adb")
    if adb:
        return adb
    home = os.environ.get("ANDROID_HOME") or os.path.join(
        os.path.expanduser("~"), "android-sdk"
    )
    candidate = os.path.join(home, "platform-tools", "adb")
    if os.path.isfile(candidate):
        return candidate
    raise BridgeError("adb 未找到：设置 ANDROID_HOME 或把 adb 放入 PATH")


def adb_run(args, timeout=12):
    cmd = [find_adb()] + list(args)
    try:
        return subprocess.run(
            cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            text=True, timeout=timeout,
        )
    except subprocess.TimeoutExpired:
        raise BridgeError("adb 超时：" + " ".join(args))


def parse_discovery_line(line):
    """解析 `[debug-bridge] listening on 127.0.0.1:<port> token=<token>`。"""
    match = DISCOVERY_RE.search(line or "")
    if not match:
        return None
    return int(match.group(1)), match.group(2)


def token_file_args(device, package, use_run_as=False):
    """token 文件兜底命令：run-as 必须在 shell 之后（拼错即静默读不到）。"""
    prefix = ["run-as", package] if use_run_as else []
    return (
        (["-s", device] if device else [])
        + ["shell"] + prefix
        + ["cat", TOKEN_FILE.format(pkg=package)]
    )


def discover(device=None, port=None, token=None, package=DEFAULT_PACKAGE):
    """logcat 优先，token 持久化文件兜底（Q7）；随后 adb forward。"""
    if port and token:
        selected = (int(port), token)
    else:
        if port or token:
            raise BridgeError("--port 与 --token 必须同时给出，或都不给走自动发现")
        logcat_args = (["-s", device] if device else []) + [
            "logcat", "-d", "-s", "debug-bridge"
        ]
        out = adb_run(logcat_args, timeout=15).stdout
        hits = [parse_discovery_line(line) for line in out.splitlines()]
        hits = [hit for hit in hits if hit]
        selected = hits[-1] if hits else None

        if selected is None:
            for use_run_as in (False, True):
                args = token_file_args(device, package, use_run_as)
                raw = adb_run(args, timeout=10).stdout.strip()
                if not raw:
                    continue
                try:
                    record = json.loads(raw)
                    if record.get("token") and int(record.get("port", 0)) > 0:
                        selected = (int(record["port"]), str(record["token"]))
                        break
                except (ValueError, TypeError):
                    continue

    if selected is None:
        raise BridgeError(
            "桥发现失败：logcat 无 listening 行且 app 私有 token 文件不可读"
        )
    found_port, found_token = selected
    forward_args = (["-s", device] if device else []) + [
        "forward", "tcp:%d" % found_port, "tcp:%d" % found_port
    ]
    result = adb_run(forward_args)
    if result.returncode != 0:
        raise BridgeError("adb forward 失败：" + result.stderr.strip())
    return found_port, found_token


class Bridge:
    """HTTP 客户端；动作结果一律读 result 字段（AI_INTEGRATION.md §4.4）。"""

    def __init__(self, port, token, timeout=HTTP_TIMEOUT):
        self.base = "http://127.0.0.1:%d" % int(port)
        self.headers = {
            "Authorization": "Bearer " + token,
            "Content-Type": "application/json",
        }
        self.timeout = timeout

    def request(self, method, path, body=None):
        data = None
        if body is not None:
            data = json.dumps(body, ensure_ascii=False).encode("utf-8")
        req = urllib.request.Request(
            self.base + path, data=data, headers=self.headers, method=method
        )
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as response:
                raw = response.read().decode("utf-8", "replace")
                status = response.status
        except urllib.error.HTTPError as exc:
            raw = exc.read().decode("utf-8", "replace")
            status = exc.code
        except urllib.error.URLError as exc:
            raise BridgeError("HTTP %s %s 失败：%s" % (method, path, exc.reason))
        try:
            payload = json.loads(raw) if raw else {}
        except ValueError:
            raise BridgeError("非 JSON 响应：%s %s -> %s" % (method, path, raw[:120]))
        if isinstance(payload, dict):
            payload.setdefault("httpStatus", status)
        return payload

    def get(self, path, query=None):
        suffix = "?" + urllib.parse.urlencode(query) if query else ""
        return self.request("GET", path + suffix)

    def post(self, path, body=None):
        return self.request("POST", path, body or {})

    def self_check(self):
        return self.get("/debug/self-check")

    def state(self):
        return self.get("/debug/state")

    def ui_tree(self):
        return self.get("/debug/ui-tree")

    def logs(self, since=0):
        return self.get("/debug/logs", {"since": since})

    def actions(self, contract_version=None):
        query = {"contractVersion": contract_version} if contract_version else None
        return self.get("/debug/actions", query)

    def capabilities(self, view=None):
        return self.get("/debug/capabilities", {"view": view} if view else None)

    def action(self, name, args=None):
        return self.post("/debug/action", {"action": name, "args": args or {}})

    def screenshot(self):
        return self.get("/debug/screenshot")

    def plan(self, target_node_id=None, top_k=None, params=None,
             feature_id=None):
        body = {
            "targetNodeId": target_node_id,
            "targetCapabilityId": feature_id,
            "params": params or {},
        }
        if top_k is not None:
            body["policy"] = {"topK": top_k}
        return self.post("/debug/plan", body)

    def submit_run(self, steps=None, mode="STRICT", max_steps=20,
                   expected_state_revision=None):
        body = {"policy": {"mode": mode, "maxSteps": max_steps}}
        if steps:
            body["steps"] = steps
        if expected_state_revision is not None:
            body["expectedStateRevision"] = expected_state_revision
        return self.post("/debug/runs", body)

    def run_status(self, run_id):
        return self.get("/debug/runs/%s" % urllib.parse.quote(run_id))

    def cancel_run(self, run_id):
        return self.post("/debug/runs/%s/cancel" % urllib.parse.quote(run_id), {})


# ---------------------------------------------------------------------------
# 动作契约自发现（AI_INTEGRATION.md §4.7.3）：不硬编码动作名 / 参数表
# ---------------------------------------------------------------------------

def load_contract(bridge, negotiate=False):
    payload = bridge.actions()
    if not payload.get("ok"):
        raise BridgeError("/debug/actions 不可用：%s" % payload.get("error", payload))
    version = payload.get("contractVersion")
    contract = {
        item["id"]: item.get("argsSpec")
        for item in payload.get("actions", [])
        if item.get("id")
    }
    gaps = [gap.get("id") for gap in payload.get("knownGaps", [])]
    if negotiate and version:
        check = bridge.actions(contract_version=version)
        if check.get("error") == "contract_version_mismatch":
            raise BridgeError("动作契约版本已变更，需重新适配：" + json.dumps(check, ensure_ascii=False))
    return {"version": version, "actions": contract, "knownGaps": gaps}


def validate_args(action, args, contract):
    """提交前离线校验；返回问题清单，空 = 通过。"""
    problems = []
    if action not in contract["actions"]:
        problems.append("unknown_action: %s（可用：%s）" % (
            action, ", ".join(sorted(contract["actions"]))))
        return problems
    spec = contract["actions"][action]
    if spec is None:
        return problems
    for name, rule in spec.items():
        if isinstance(rule, dict) and rule.get("required") and name not in args:
            problems.append("缺少必填参数：%s.%s" % (action, name))
    for name, value in args.items():
        rule = spec.get(name)
        if rule is None:
            problems.append("未知参数：%s.%s" % (action, name))
            continue
        expected = rule.get("type") if isinstance(rule, dict) else None
        if expected == "boolean" and not isinstance(value, bool):
            problems.append("参数类型错误：%s.%s 应为 boolean" % (action, name))
        elif expected == "number" and (
            isinstance(value, bool) or not isinstance(value, (int, float))
        ):
            problems.append("参数类型错误：%s.%s 应为 number" % (action, name))
        elif expected == "string" and not isinstance(value, str):
            problems.append("参数类型错误：%s.%s 应为 string" % (action, name))
    return problems


def assert_result(response, action):
    """外层 ok 只表示受理；成败看 result.ok（§4.4）。"""
    if not response.get("ok"):
        raise BridgeError(
            "%s 未被受理：%s（HTTP %s）" % (
                action, response.get("error", ""), response.get("httpStatus")
            )
        )
    result = response.get("result")
    if not isinstance(result, dict):
        raise BridgeError("%s 响应缺 result 字段" % action)
    if result.get("ok") is not True:
        clue = {
            key: result[key]
            for key in ("error", "available", "candidates", "hint")
            if key in result
        }
        raise BridgeError("%s 失败：%s" % (action, json.dumps(clue, ensure_ascii=False)))
    return result


def wait_ui(bridge, anchor, timeout_ms=5000):
    args = dict(anchor)
    args.setdefault("timeoutMs", timeout_ms)
    return assert_result(bridge.action("wait_ui", args), "wait_ui")


# ---------------------------------------------------------------------------
# 场景执行与断言报告（§7 步 3-6；断言判定在外部 Runner）
# ---------------------------------------------------------------------------

PAGES_SCENARIO = {
    "name": "goodhub-pages-smoke",
    "steps": [
        {"name": "home", "action": "shell_home", "args": {},
         "expect": {"node": "/shell/chat"}},
        {"name": "settings", "action": "shell_navigate", "args": {"page": "SETTINGS"},
         "expect": {"node": "/shell/settings", "ui": {"text": "设置"}}},
        {"name": "resource-center", "action": "shell_navigate",
         "args": {"page": "RESOURCE_CENTER"},
         "expect": {"node": "/shell/resource_center", "ui": {"text": "资源中心"}}},
        {"name": "memory-board", "action": "shell_navigate", "args": {"page": "MEMORY_BOARD"},
         "expect": {"node": "/shell/memory_board", "ui": {"text": "记忆板"}}},
        {"name": "task-ledger", "action": "shell_navigate", "args": {"page": "TASK_LEDGER"},
         "expect": {"node": "/shell/task_ledger", "ui": {"text": "任务账本"}}},
        {"name": "update", "action": "shell_navigate", "args": {"page": "UPDATE"},
         "expect": {"node": "/shell/update", "ui": {"text": "更新"}}},
        {"name": "back-home", "action": "shell_home", "args": {},
         "expect": {"node": "/shell/chat"}},
    ],
}


def check_expect(bridge, expect, timeout_ms):
    """逐项断言；返回 (ok, detail)。"""
    details = {}
    try:
        if "ui" in expect:
            result = wait_ui(bridge, expect["ui"], timeout_ms)
            details["ui"] = {
                "matchCount": result.get("matchCount"),
                "waitedMs": result.get("waitedMs"),
            }
        if "node" in expect or "stateEquals" in expect:
            app = bridge.state().get("app", {})
            if "node" in expect and app.get("shell") != expect["node"]:
                raise BridgeError(
                    "节点断言失败：期望 %s，实际 %s" % (expect["node"], app.get("shell"))
                )
            if "stateEquals" in expect:
                for key, value in expect["stateEquals"].items():
                    if app.get(key) != value:
                        raise BridgeError(
                            "状态断言失败：%s 期望 %r，实际 %r" % (
                                key, value, app.get(key)
                            )
                        )
            details["node"] = app.get("shell")
        if "screenshot" in expect:
            payload = bridge.screenshot()
            raw = payload.get("data")
            if not raw:
                raise BridgeError("截图断言失败：无 data 字段")
            with open(expect["screenshot"], "wb") as handle:
                handle.write(base64.b64decode(raw))
            details["screenshot"] = expect["screenshot"]
        return True, details
    except BridgeError as exc:
        return False, {"error": str(exc)}


def run_scenario(bridge, scenario, contract, timeout_ms=5000, dry_run=False):
    results = []
    steps = scenario.get("steps", [])
    for index, step in enumerate(steps, 1):
        name = step.get("name", "step-%d" % index)
        action = step.get("action")
        args = step.get("args", {})
        record = {"name": name, "action": action, "ok": False}
        problems = validate_args(action, args, contract) if action else ["缺少 action"]
        if problems:
            record["error"] = "; ".join(problems)
        elif dry_run:
            record.update(ok=True, skipped=True, expect=step.get("expect", {}))
        else:
            started = time.time()
            try:
                assert_result(bridge.action(action, args), action)
                ok, detail = check_expect(
                    bridge, step.get("expect", {}), timeout_ms
                )
                record.update(ok=ok, detail=detail)
            except BridgeError as exc:
                record["error"] = str(exc)
            record["durationMs"] = int((time.time() - started) * 1000)
        results.append(record)
    passed = sum(1 for item in results if item["ok"])
    return {
        "name": scenario.get("name", "unnamed"),
        "ok": passed == len(results),
        "total": len(results),
        "passed": passed,
        "failed": len(results) - passed,
        "contractVersion": contract["version"],
        "knownGaps": contract["knownGaps"],
        "results": results,
    }


def poll_run(bridge, run_id, timeout_seconds=30):
    deadline = time.time() + timeout_seconds
    while time.time() < deadline:
        status = bridge.run_status(run_id)
        if status.get("status") in TERMINAL:
            return status
        time.sleep(0.5)
    raise BridgeError("run %s 在 %ss 内未终态" % (run_id, timeout_seconds))


# ---------------------------------------------------------------------------
# featureIds 消费（纯 SDK 面）：capabilityCatalog 枚举 → plan(targetCapabilityId)
# → runs → 轮询；feature 动作由 SDK PlanLowering 自动降级为步骤，客户端零执行逻辑。
# ---------------------------------------------------------------------------

def feature_ids(caps):
    """capabilityCatalog → [(nodeId, featureId)]，保持 SDK 声明序。

    catalog 线上仅透出 featureIds 字符串（riskLevel 在 plan 响应步级透出，
    提交前判定，见 run_feature_flows）。
    """
    rows = []
    for node in caps.get("capabilityCatalog", []):
        for fid in node.get("featureIds") or []:
            rows.append((node.get("nodeId", ""), fid))
    return rows


def plan_risk(plan):
    """从 plan 响应步级收集 riskLevel（SDK 0.5.5 起透出，客户端不推断）。"""
    risks = {s.get("riskLevel") for s in plan.get("steps") or []
             if s.get("riskLevel")}
    return risks or {"SAFE"}


def run_feature_flows(bridge, features, top_k=1, poll_timeout=30,
                      include_risk=False):
    """逐 featureId 走 SDK 编排全链；步级全 SAFE 自动执行，含非 SAFE 默认
    跳过（SKIPPED_RISK，--include-risk 显式放行）——riskLevel 由 SDK plan
    线上透出，客户端零执行逻辑。"""
    summary = {"ok": True, "total": 0, "passed": 0, "results": []}
    for node_id, fid in features:
        row = {"featureId": fid, "nodeId": node_id}
        try:
            plan = bridge.plan(feature_id=fid, top_k=top_k)
            if not plan.get("ok"):
                raise BridgeError("plan 失败：%s" % plan.get("error"))
            steps = plan.get("steps") or []
            if not steps:
                raise BridgeError("plan 未产出 steps")
            row["plannedSteps"] = len(steps)
            risks = plan_risk(plan)
            if risks - {"SAFE"} and not include_risk:
                row.update(status="SKIPPED_RISK", riskLevels=sorted(risks))
                summary["results"].append(row)
                continue
            submitted = bridge.submit_run(steps=steps)
            if not submitted.get("ok"):
                raise BridgeError("run 提交失败：%s" % submitted.get("error"))
            status = poll_run(bridge, submitted["runId"], poll_timeout)
            row.update(
                status=status.get("status"),
                totalSteps=status.get("totalSteps"),
                lifecycleErrors=status.get("lifecycleErrors"),
                failedTraces=[
                    t for t in status.get("traces", []) if not t.get("success")
                ],
            )
            if status.get("status") != "COMPLETED":
                row["error"] = "终态非 COMPLETED"
        except BridgeError as exc:
            row["status"] = "FAILED"
            row["error"] = str(exc)
        summary["results"].append(row)
    summary["total"] = len(features)
    summary["passed"] = sum(
        1 for r in summary["results"]
        if r.get("status") in ("COMPLETED", "SKIPPED_RISK")
    )
    summary["ok"] = summary["passed"] == summary["total"]
    return summary


# ---------------------------------------------------------------------------
# toolbox 契约：--json 预检 / --self-test 金丝雀
# ---------------------------------------------------------------------------

def missing_ports(ports):
    """统一节点源口径：debugNodeProvider 在场即不把 legacy uiTreeProvider 当缺口。"""
    missing = [name for name, ready in ports.items() if not ready]
    if "uiTreeProvider" in missing and ports.get("debugNodeProvider"):
        missing.remove("uiTreeProvider")
    return missing


def precheck(opts):
    try:
        port, token = discover(opts.device, opts.port, opts.token, opts.package)
        bridge = Bridge(port, token, opts.timeout)
        report = bridge.self_check()
        if not report.get("ok"):
            return False, "error", "/debug/self-check 不可用", (
                "确认 debug 包已启动且端口/token 未过期"
            )
        ports = report.get("ports", {})
        missing = missing_ports(ports)
        if missing:
            return False, "error", "桥已连通但端口未注入：" + ", ".join(missing), (
                "按 README 宿主三步补齐 DebugBridge 构造端口"
            )
        return True, "info", "桥已连通（port=%d，%d 端口齐备，contract=%s）" % (
            port, len(ports), report.get("contractVersion")
        ), None
    except BridgeError as exc:
        return False, "error", str(exc), (
            "先 `toolbox run build-apk --install` 装 debug 包并启动，再重跑"
        )


def self_test():
    """离线金丝雀：用已知坏样本证明校验器真能抓坏。"""
    try:
        good = parse_discovery_line(
            "I debug-bridge: [debug-bridge] listening on 127.0.0.1:38421 token=AbC-123"
        )
        bad = parse_discovery_line("I debug-bridge: bridge stopped")
        assert good == (38421, "AbC-123"), good
        assert bad is None, bad
        assert token_file_args(None, DEFAULT_PACKAGE, True)[:2] == [
            "shell", "run-as"
        ], "token 文件兜底命令顺序错误"

        contract = {"version": "1", "actions": {
            "tap_node": {"key": {"type": "string"}, "index": {"type": "number"}},
            "wait_ui": {"text": {"type": "string"},
                        "timeoutMs": {"type": "number"}},
            "set_text": {"value": {"type": "string", "required": True}},
            "shell_navigate": {"page": {"type": "string", "required": True}},
            "shell_back": None,
            "shell_home": None,
        }, "knownGaps": []}
        assert validate_args("set_text", {}, contract), "必填参数漏检"
        assert validate_args("no_such_action", {}, contract), "未知动作漏检"
        assert validate_args("tap_node", {"index": "x"}, contract), "类型错误漏检"
        assert validate_args("tap_node", {"bogus": 1}, contract), "未知参数漏检"
        assert not validate_args("shell_navigate", {"page": "SETTINGS"}, contract)
        assert "uiTreeProvider" not in missing_ports(
            {"debugNodeProvider": True, "uiTreeProvider": False}
        ), "统一节点源误判缺口"
        assert "uiTreeProvider" in missing_ports(
            {"debugNodeProvider": False, "uiTreeProvider": False}
        ), "双缺节点源漏检"

        try:
            assert_result({"ok": True, "result": {"ok": False, "error": "node_not_found"}},
                          "tap_node")
            raise AssertionError("result.ok=false 未被判失败")
        except BridgeError:
            pass
        try:
            assert_result({"ok": False, "error": "not_configured", "httpStatus": 501},
                          "ui-tree")
            raise AssertionError("外层 ok=false 未被判失败")
        except BridgeError:
            pass

        report = run_scenario(
            FakeBridge(), PAGES_SCENARIO, contract, dry_run=True
        )
        assert report["ok"] and report["total"] == 7, report
        print("self-test: OK（发现行/契约校验/双层 ok/场景干跑四组金丝雀通过）")
        return 0
    except (AssertionError, KeyError, TypeError) as exc:
        print("self-test: FAIL - %s" % exc)
        return 2


class FakeBridge:
    """--self-test 用的空桥；dry-run 路径不得触网。"""

    def action(self, name, args):
        raise AssertionError("dry-run 不应调用 action")


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------

def build_parser():
    ap = argparse.ArgumentParser(
        description=__doc__.splitlines()[0],
        epilog=(
            "示例：ui-agent --json；ui-agent doctor；ui-agent tree；"
            "ui-agent assert '{\"text\":\"设置\"}'；"
            "ui-agent run --builtin pages-smoke --report /tmp/report.json；"
            "ui-agent flow --target /shell/update --poll-timeout 30"
        ),
    )
    ap.add_argument("--json", action="store_true", help="仅输出一行 JSON 预检结论（不跑任务）")
    ap.add_argument("--self-test", action="store_true", help="离线金丝雀自检")
    ap.add_argument("--device", help="adb 设备序列号")
    ap.add_argument("--port", type=int, help="桥端口（须与 --token 同给，跳过发现）")
    ap.add_argument("--token", help="桥 token（须与 --port 同给）")
    ap.add_argument("--package", default=DEFAULT_PACKAGE, help="宿主包名（token 文件兜底）")
    ap.add_argument("--timeout", type=float, default=HTTP_TIMEOUT, help="HTTP 超时秒数")

    sub = ap.add_subparsers(dest="command")
    sub.add_parser("doctor", help="GET /debug/self-check 端口注入状态")
    sub.add_parser("tree", help="GET /debug/ui-tree 语义树")
    sub.add_parser("state", help="GET /debug/state 状态快照")
    sub.add_parser("capabilities", help="GET /debug/capabilities 能力全景")

    act = sub.add_parser("action", help="POST /debug/action；args 为 JSON 对象")
    act.add_argument("name", help="动作名（以 /debug/actions 契约为准）")
    act.add_argument("args", nargs="?", default="{}", help="JSON 对象参数")

    assertion = sub.add_parser("assert", help="wait_ui 语义断言（结果在 result.matchCount）")
    assertion.add_argument("anchor", help="定位锚点 JSON，如 '{\"text\":\"设置\"}'")
    assertion.add_argument("--timeout-ms", type=int, default=5000)

    run = sub.add_parser("run", help="执行场景并输出断言报告")
    run.add_argument("--scenario", help="场景 JSON 文件")
    run.add_argument("--builtin", choices=["pages-smoke"], help="内置场景")
    run.add_argument("--report", help="报告落盘路径（默认仅 stdout）")
    run.add_argument("--timeout-ms", type=int, default=5000)
    run.add_argument("--dry-run", action="store_true", help="只校验动作参数，不下发")

    flow = sub.add_parser("flow", help="能力全景 → plan → runs → 轮询（§4.7 / §7 步 8）")
    flow.add_argument("--target", required=True, help="目标节点 id，如 /shell/update")
    flow.add_argument("--top-k", type=int, default=1)
    flow.add_argument("--poll-timeout", type=int, default=30)

    gen = sub.add_parser(
        "genfeatures",
        help="纯 SDK 消费：capabilityCatalog featureIds → plan(targetCapabilityId) → runs → 轮询",
    )
    gen.add_argument(
        "--include-risk", action="store_true",
        help="非 SAFE 级能力也提交执行（默认按 plan 步级 riskLevel 门控：含非 SAFE 即跳过）",
    )
    gen.add_argument("--only", action="append", help="仅处理指定 featureId（可多次）")
    gen.add_argument("--top-k", type=int, default=1)
    gen.add_argument("--poll-timeout", type=int, default=30)
    gen.add_argument("--report", help="汇总报告落盘路径（默认仅 stdout）")
    return ap


def connect(opts):
    port, token = discover(opts.device, opts.port, opts.token, opts.package)
    bridge = Bridge(port, token, opts.timeout)
    contract = load_contract(bridge, negotiate=True)
    return bridge, contract


def emit(payload, report_path=None):
    text = json.dumps(payload, ensure_ascii=False, indent=2)
    if report_path:
        with open(report_path, "w", encoding="utf-8") as handle:
            handle.write(text + "\n")
    print(text)


def main():
    opts = build_parser().parse_args()
    if opts.self_test:
        sys.exit(self_test())
    if opts.json:
        ok, severity, message, remedy = precheck(opts)
        line = {"status": "OK" if ok else "FAIL", "severity": severity,
                "message": message}
        if remedy:
            line["remedy"] = remedy
        print(json.dumps(line, ensure_ascii=False))
        sys.exit(0 if ok else 1)
    if not opts.command:
        build_parser().print_help()
        sys.exit(2)

    try:
        bridge, contract = connect(opts)
        if opts.command == "doctor":
            emit(bridge.self_check())
        elif opts.command == "tree":
            emit(bridge.ui_tree())
        elif opts.command == "state":
            emit(bridge.state())
        elif opts.command == "capabilities":
            emit(bridge.capabilities())
        elif opts.command == "action":
            try:
                args = json.loads(opts.args)
            except ValueError as exc:
                raise BridgeError("args 非法 JSON：%s" % exc)
            if not isinstance(args, dict):
                raise BridgeError("args 必须是 JSON 对象")
            problems = validate_args(opts.name, args, contract)
            if problems:
                raise BridgeError("; ".join(problems))
            result = assert_result(bridge.action(opts.name, args), opts.name)
            emit(result)
        elif opts.command == "assert":
            try:
                anchor = json.loads(opts.anchor)
            except ValueError as exc:
                raise BridgeError("锚点非法 JSON：%s" % exc)
            result = wait_ui(bridge, anchor, opts.timeout_ms)
            emit(result)
        elif opts.command == "run":
            if opts.builtin == "pages-smoke":
                scenario = PAGES_SCENARIO
            elif opts.scenario:
                with open(opts.scenario, encoding="utf-8") as handle:
                    scenario = json.load(handle)
            else:
                raise BridgeError("run 需 --builtin pages-smoke 或 --scenario <file>")
            report = run_scenario(
                bridge, scenario, contract, opts.timeout_ms, opts.dry_run
            )
            emit(report, opts.report)
            sys.exit(0 if report["ok"] else 1)
        elif opts.command == "genfeatures":
            caps = bridge.capabilities()
            if not caps.get("ok"):
                raise BridgeError("capabilities 不可用：%s" % caps.get("error"))
            features = feature_ids(caps)
            if opts.only:
                wanted = set(opts.only)
                features = [f for f in features if f[1] in wanted]
            summary = run_feature_flows(
                bridge, features,
                top_k=opts.top_k, poll_timeout=opts.poll_timeout,
                include_risk=opts.include_risk,
            )
            emit(summary, opts.report)
            sys.exit(0 if summary["ok"] else 1)
        elif opts.command == "flow":
            caps = bridge.capabilities()
            if not caps.get("ok"):
                raise BridgeError("capabilities 不可用：%s" % caps.get("error"))
            plan = bridge.plan(target_node_id=opts.target, top_k=opts.top_k)
            if not plan.get("ok"):
                raise BridgeError("plan 失败：%s" % plan.get("error"))
            steps = plan.get("steps") or []
            if not steps:
                raise BridgeError("plan 未产出 steps：%s" % json.dumps(plan, ensure_ascii=False))
            submitted = bridge.submit_run(steps=steps)
            if not submitted.get("ok"):
                raise BridgeError("run 提交失败：%s" % submitted.get("error"))
            run_id = submitted["runId"]
            status = poll_run(bridge, run_id, opts.poll_timeout)
            emit({"runId": run_id, "status": status.get("status"),
                  "currentStepIndex": status.get("currentStepIndex"),
                  "totalSteps": status.get("totalSteps"),
                  "lifecycleErrors": status.get("lifecycleErrors"),
                  "traces": [trace for trace in status.get("traces", [])
                             if not trace.get("success")]})
            sys.exit(0 if status.get("status") == "COMPLETED" else 1)
    except BridgeError as exc:
        print("✗ %s" % exc, file=sys.stderr)
        print("[remedy] 先跑 `ui-agent --json` 预检桥发现与端口注入状态", file=sys.stderr)
        sys.exit(2)
    except OSError as exc:
        print("✗ 文件 IO 失败：%s" % exc, file=sys.stderr)
        sys.exit(2)


if __name__ == "__main__":
    main()
