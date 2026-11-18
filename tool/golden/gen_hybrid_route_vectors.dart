/// P0 黄金向量生成器 · hybrid 路由判定（设计稿 native-migration.md §3 P0）。
///
/// 镜像源：test/coordinator/hybrid_send_golden_test.dart（EngineDied 归因过滤
/// 十断言逐字转录）+ collectHybridRouteProbes 决策公式（wantDevice =
/// offline || !shouldUseCloud || preferOnDevice；gate 为 advisory 只留痕）。
/// 全常量、重复运行字节一致。
///
/// 运行：flutter test tool/golden/gen_hybrid_route_vectors.dart
library;

import 'dart:convert';
import 'dart:io';

void main() {
  final vectors = {
    'rules': {
      'eviction_died': 'op=eviction_died：reason 串 → evictionLifecycleDied 布尔；镜像 hybrid_send_golden_test 归因过滤断言（大小写不敏感、关键字 contains）',
      'route_probes': 'op=route_probes：探针注入 → collectHybridRouteProbes 决策快照；wantDevice = offline || !shouldUseCloud || preferOnDevice；gate 为 advisory（只留痕不拦截，重试仍失败=unknown 如实留痕，2026-11-18 [P0-8/1] 修实现对齐）；探针异常视作在线/后台（DEGRADE 方向=朝向更丰富路径）',
      'degraded': 'serverFailures>0 时执行 reportServerError(500) N 次（maxConsecutiveServerErrors=2 → 冷却期内 shouldUseCloud=false）',
    },
    'cases': [
      {'family': 'eviction_died', 'reason': 'session_aborted_by_eviction', 'died': true},
      {'family': 'eviction_died', 'reason': 'SESSION_ABORTED_BY_EVICTION', 'died': true},
      {'family': 'eviction_died', 'reason': 'data plane eof', 'died': true},
      {'family': 'eviction_died', 'reason': 'session_loading', 'died': true},
      {'family': 'eviction_died', 'reason': 'session_epoch_mismatch', 'died': true},
      {'family': 'eviction_died', 'reason': 'session_model_mismatch', 'died': true},
      {'family': 'eviction_died', 'reason': 'native crash SIGSEGV', 'died': false},
      {'family': 'eviction_died', 'reason': 'watchdog timeout', 'died': false},
      {'family': 'eviction_died', 'reason': 'ipc deadlock', 'died': false},
      {'family': 'route_probes', 'name': 'default_online_cloud'},
      {'family': 'route_probes', 'name': 'offline_force_device', 'offline': true},
      {'family': 'route_probes', 'name': 'prefer_device', 'preferOnDevice': true},
      {'family': 'route_probes', 'name': 'cloud_degraded_cooldown', 'serverFailures': 2},
      {'family': 'route_probes', 'name': 'gate_fail_advisory_only', 'gate': {'pass': false, 'reason': '内存档位不足'}},
      {'family': 'route_probes', 'name': 'gate_probe_always_throws', 'gateThrows': true},
      {'family': 'route_probes', 'name': 'offline_probe_throws_online', 'offlineThrows': true},
    ],
  };

  final out = File('test/golden/hybrid_route_vectors.json');
  out.writeAsStringSync(const JsonEncoder.withIndent('  ').convert(vectors));
  stdout.writeln('written: ${out.path} (${(vectors['cases'] as List).length} cases)');
}
