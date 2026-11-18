/// P0 黄金向量执行器 · 工具调用流解析（设计稿 native-migration.md §3 P0）。
///
/// 消费 test/golden/tool_accum_vectors.json：op=accum 脚本驱动
/// CloudStreamAccumulator，正文/成品调用/toAssistantMessage 投影/协议违规
/// 与向量 expect 逐字对拍。
/// 铁律：向量 expect 为只读契约——红=实现漂移或转录错误，禁改向量迁就。
library;

import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:goodhub/core/errors/cloud_llm_error.dart';
import 'package:goodhub/llm/cloud/cloud_llm.dart';
import 'package:goodhub/llm/cloud/tool_call_accumulator.dart';

CloudStreamEvent _eventFromScript(Map<String, dynamic> e) {
  if (e['text'] is String) return CloudTextDelta(e['text'] as String);
  if (e['thinking'] is String) return CloudThinkingDelta(e['thinking'] as String);
  if (e['toolCall'] is Map) {
    final tc = e['toolCall'] as Map<String, dynamic>;
    return CloudToolCallDelta(
      index: tc['index'] as int,
      id: tc['id'] as String?,
      name: tc['name'] as String?,
      argumentsDelta: (tc['argumentsDelta'] ?? '') as String,
    );
  }
  final done = e['done'] as Map<String, dynamic>;
  final usage = done['usage'] as Map<String, dynamic>?;
  return CloudDone(
    finishReason: CloudFinishReason.values.byName(done['reason'] as String),
    usage: usage == null
        ? null
        : CloudUsage(
            promptTokens: usage['promptTokens'] as int,
            completionTokens: usage['completionTokens'] as int,
          ),
  );
}

void main() {
  final vectors = jsonDecode(
    File('test/golden/tool_accum_vectors.json').readAsStringSync(),
  ) as Map<String, dynamic>;
  final cases = (vectors['cases'] as List).cast<Map<String, dynamic>>();

  group('golden tool accum', () {
    for (final c in cases) {
      test(c['name'] as String, () {
        final acc = CloudStreamAccumulator();
        for (final e in (c['script'] as List).cast<Map<String, dynamic>>()) {
          acc.add(_eventFromScript(e));
        }

        final expectMap = c['expect'] as Map<String, dynamic>;
        if (expectMap['protocolError'] == true) {
          expect(() => acc.toolCalls, throwsA(isA<CloudProtocolException>()));
          return;
        }
        if (expectMap['text'] != null) {
          expect(acc.text, expectMap['text']);
        }
        if (expectMap['finishReason'] != null) {
          expect(
            acc.finishReason,
            CloudFinishReason.values.byName(expectMap['finishReason'] as String),
          );
        }
        if (expectMap['calls'] != null) {
          final calls = acc.toolCalls;
          final expectCalls = (expectMap['calls'] as List).cast<Map<String, dynamic>>();
          expect(calls, hasLength(expectCalls.length));
          for (var i = 0; i < expectCalls.length; i++) {
            expect(calls[i].id, expectCalls[i]['id']);
            expect(calls[i].name, expectCalls[i]['name']);
            expect(calls[i].argumentsJson, expectCalls[i]['argumentsJson']);
          }
        }
        if (expectMap.containsKey('assistantContent') ||
            expectMap.containsKey('assistantToolNames')) {
          final msg = acc.toAssistantMessage();
          if (expectMap['assistantContent'] != null) {
            expect(msg.content, expectMap['assistantContent']);
          } else {
            expect(msg.content, isNull);
          }
          if (expectMap['assistantToolNames'] != null) {
            expect(msg.toolCalls.map((c) => c.name),
                (expectMap['assistantToolNames'] as List).cast<String>());
          }
        }
        if (expectMap['usage'] != null) {
          final u = expectMap['usage'] as Map<String, dynamic>;
          expect(acc.usage?.promptTokens, u['promptTokens']);
          expect(acc.usage?.completionTokens, u['completionTokens']);
        }
      });
    }
  });
}
