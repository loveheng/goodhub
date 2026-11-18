/// P0 黄金向量执行器 · 流式事件重放（设计稿 native-migration.md §3 P0）。
///
/// 消费 test/golden/stream_replay_vectors.json：按 op=replay 脚本驱动 AgentLoop
/// （假引擎/假执行器/假熔断 delegate 与源测试同构），事件流经与源测试 `_render`
/// 同构的规则渲染成快照后与向量 expect 逐字对拍。
/// 铁律：向量 expect 为只读契约——红=实现漂移或转录错误，修实现或走语义评审，禁改向量迁就。
library;

import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:goodhub/coordinator/agent_loop.dart';
import 'package:goodhub/core/errors/inference_error.dart';
import 'package:goodhub/coordinator/tool_breaker.dart';
import 'package:goodhub/llm/cloud/cloud_llm.dart';

class ScriptedEngine implements CloudLlmEngine {
  final List<List<Map<String, dynamic>>> script = [];
  final List<CloudChatRequest> calls = [];
  void Function()? onAbortMarker;

  @override
  String get name => 'scripted';

  @override
  Stream<CloudStreamEvent> send(CloudChatRequest request, {void Function()? onActivity}) {
    calls.add(request);
    if (calls.length > script.length) {
      throw StateError('多出的一轮推理（第 ${calls.length} 轮）——时序与脚本不符');
    }
    return Stream.fromIterable(
      script[calls.length - 1].expand((e) {
        if (e['abort'] == true) {
          onAbortMarker?.call();
          return <CloudStreamEvent>[];
        }
        if (e['toolCall'] is Map) {
          final tc = e['toolCall'] as Map<String, dynamic>;
          // 镜像源测试 toolCallStream：name delta → argumentsDelta 两事件（args 缺省 '{}'）。
          return <CloudStreamEvent>[
            CloudToolCallDelta(index: 0, id: tc['id'] as String, name: tc['name'] as String),
            CloudToolCallDelta(index: 0, argumentsDelta: (tc['args'] ?? '{}') as String),
          ];
        }
        if (e['text'] is String) return <CloudStreamEvent>[CloudTextDelta(e['text'] as String)];
        return <CloudStreamEvent>[
          CloudDone(finishReason: CloudFinishReason.values.byName(e['done'] as String)),
        ];
      }),
    );
  }
}

class ScriptedExecutor implements ToolExecutor {
  ScriptedExecutor(this.results, {this.beforeReturn});

  final List<Map<String, dynamic>> results;
  Future<void> Function(int index)? beforeReturn;

  /// 向量 executorThrowMessage：首次执行抛 Exception（镜像源测试 executor.throwOnNext）。
  String? throwMessage;

  /// 向量 executorEmitProgress：第 executeIndex 个执行调用返回前发射进度帧。
  List<Map<String, dynamic>> emitProgress = [];
  void Function(String name, int current, int total, String? message)? onEmit;

  @override
  Future<ToolExecutionResult> execute(AssembledToolCall call) async {
    final i = _i++;
    await beforeReturn?.call(i);
    for (final p in emitProgress) {
      if (p['executeIndex'] == i) {
        onEmit?.call(p['name'] as String, p['current'] as int, p['total'] as int,
            p['message'] as String?);
      }
    }
    if (i == 0 && throwMessage != null) throw Exception(throwMessage);
    final r = i < results.length ? results[i] : results.last;
    return ToolExecutionResult(content: r['content'] as String, isError: (r['isError'] ?? false) as bool);
  }

  int _i = 0;
}

class RecordingBlockDelegate implements BlockDelegate {
  final reports = <BreakerReport>[];

  String? manualResult;

  @override
  Future<BreakerResolution> onBreakerTripped(BreakerReport report) async {
    reports.add(report);
    return manualResult == null ? const SkipOnce() : ManualResult(manualResult!);
  }

  @override
  Future<bool> onStepWallReached(StepWallReport report) async => false;
}

/// 与源测试 `_render` 同构的快照渲染（事件 → 形态字符串，顺序敏感）。
List<String> renderSnapshot(List<AgentLoopEvent> events) => [
      for (final e in events)
        switch (e) {
          LoopTextDelta(:final text) => 'text:$text',
          LoopThinkingDelta() => 'think',
          LoopToolCallStarted(:final call) => 'started:${call.name}',
          LoopToolProgress() => 'progress',
          LoopToolCallFinished(:final call, :final result) =>
            'finished:${call.name}|${result.content}|err=${result.isError}',
          LoopFinished(:final text, :final turns, :final finishReason) =>
            'done:turns=$turns,reason=${finishReason.name},text=$text',
        },
    ];

void main() {
  final vectors = jsonDecode(
    File('test/golden/stream_replay_vectors.json').readAsStringSync(),
  ) as Map<String, dynamic>;
  final cases = (vectors['cases'] as List).cast<Map<String, dynamic>>();

  group('golden stream replay', () {
    for (final c in cases) {
      test(c['name'] as String, () async {
        final engine = ScriptedEngine()
          ..script.addAll(
            (c['engineScript'] as List).map(
              (s) => (s as List).cast<Map<String, dynamic>>(),
            ),
          );
        final results = (c['executorResults'] as List).cast<Map<String, dynamic>>();
        final executor = ScriptedExecutor(results)
          ..throwMessage = c['executorThrowMessage'] as String?
          ..emitProgress = (c['executorEmitProgress'] as List? ?? [])
              .cast<Map<String, dynamic>>();
        final delegate = RecordingBlockDelegate()
          ..manualResult = c['manualResultForBreaker'] as String?;

        final AgentLoop loop = AgentLoop(
          engine: engine,
          executor: executor,
          blockDelegate: delegate,
          breakerThreshold: (c['breakerThreshold'] ?? 3) as int,
          maxTurns: (c['maxTurns'] ?? 8) as int,
        );
        engine.onAbortMarker = loop.abort;
        executor.onEmit = (name, current, total, message) =>
            loop.emitToolProgress(name, current, total, message);
        final abortIdx = c['abortAfterToolExecutionIndex'];
        if (abortIdx != null) {
          executor.beforeReturn = (i) async {
            if (i == abortIdx as int) loop.abort();
          };
        }

        final expectMap = c['expect'] as Map<String, dynamic>;
        final events = <AgentLoopEvent>[];
        if (c['expectException'] != null) {
          await expectLater(
            loop.run(systemPrompt: 's', userPrompt: 'u').forEach(events.add),
            throwsA(
              isA<InferenceException>(),
            ),
          );
        } else {
          await loop.run(systemPrompt: 's', userPrompt: 'u').forEach(events.add);
        }

        final snapshot = renderSnapshot(events);
        expect(snapshot, (expectMap['snapshot'] as List).cast<String>());
        expect(engine.calls.length, expectMap['engineCalls']);
        if (c['manualResultForBreaker'] != null) {
          expect(delegate.reports, isNotEmpty, reason: '熔断 delegate 必须被触发一次以上');
        }
        final breakerReports = expectMap['breakerReports'] as int?;
        if (breakerReports != null) {
          expect(delegate.reports.length, breakerReports,
              reason: '熔断排查卡触发次数须与源测试断言逐字段一致');
        }
      });
    }
  });
}
