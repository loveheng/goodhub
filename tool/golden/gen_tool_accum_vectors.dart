/// P0 黄金向量生成器 · 工具调用流解析（设计稿 native-migration.md §3 P0）。
///
/// 镜像源：test/llm/cloud/tool_call_accumulator_test.dart 八用例逐字转录
/// （分片拼接/多调用 index 升序/drain/结算点协议违规/思考链忽略/空名丢弃/
/// GLM 真名保留/纯空白名丢弃）。全常量、重复运行字节一致。
///
/// 运行：flutter test tool/golden/gen_tool_accum_vectors.dart
library;

import 'dart:convert';
import 'dart:io';

void main() {
  final vectors = {
    'rules': {
      'op': 'accum',
      'script': 'delta 形态：{"text":s} | {"thinking":s} | {"toolCall":{"index":n,"id":id?,"name":name?,"argumentsDelta":s?}} | {"done":{"reason":stop|toolCalls,"usage":{"promptTokens":n,"completionTokens":n}?}}',
      'expect': 'text=正文累积；finishReason；calls 按 index 升序成品；protocolError=true 表示结算点抛 CloudProtocolException；assistantContent/assistantToolNames=toAssistantMessage 投影',
      'parity': '期望值转录自 tool_call_accumulator_test.dart 八用例断言，逐字一致',
    },
    'cases': [
      {
        'name': 'fragment_concat_multi_index',
        'op': 'accum',
        'script': [
          {'text': '正在调用'},
          {'toolCall': {'index': 1, 'id': 'b', 'name': 'g'}},
          {'toolCall': {'index': 1, 'argumentsDelta': '{"y":'}},
          {'toolCall': {'index': 1, 'argumentsDelta': '2}'}},
          {'toolCall': {'index': 0, 'id': 'a', 'name': 'f'}},
          {'toolCall': {'index': 0, 'argumentsDelta': '{"x":1}'}},
          {'done': {'reason': 'toolCalls'}},
        ],
        'expect': {
          'text': '正在调用',
          'finishReason': 'toolCalls',
          'calls': [
            {'id': 'a', 'name': 'f', 'argumentsJson': '{"x":1}'},
            {'id': 'b', 'name': 'g', 'argumentsJson': '{"y":2}'},
          ],
        },
      },
      {
        'name': 'drain_order_with_usage',
        'op': 'accum',
        'script': [
          {'text': 'a'},
          {'text': 'b'},
          {'done': {'reason': 'stop', 'usage': {'promptTokens': 3, 'completionTokens': 2}}},
        ],
        'expect': {'text': 'ab', 'finishReason': 'stop', 'usage': {'promptTokens': 3, 'completionTokens': 2}},
      },
      {
        'name': 'assistant_message_empty_text_null',
        'op': 'accum',
        'script': [
          {'toolCall': {'index': 0, 'id': 'a', 'name': 'f'}},
          {'toolCall': {'index': 0, 'argumentsDelta': '{}'}},
          {'done': {'reason': 'toolCalls'}},
        ],
        'expect': {'assistantContent': null, 'assistantToolNames': ['f']},
      },
      {
        'name': 'missing_id_name_protocol_error',
        'op': 'accum',
        'script': [
          {'toolCall': {'index': 0, 'argumentsDelta': '{}'}},
          {'done': {'reason': 'toolCalls'}},
        ],
        'expect': {'protocolError': true},
      },
      {
        'name': 'thinking_delta_ignored',
        'op': 'accum',
        'script': [
          {'thinking': '思维链'},
          {'text': '正文'},
          {'done': {'reason': 'stop'}},
        ],
        'expect': {'text': '正文', 'finishReason': 'stop', 'assistantContent': '正文'},
      },
      {
        'name': 'empty_name_discarded',
        'op': 'accum',
        'script': [
          {'toolCall': {'index': 0, 'id': 'bad', 'name': ''}},
          {'toolCall': {'index': 0, 'argumentsDelta': '{"a":1}'}},
          {'toolCall': {'index': 1, 'id': 'ok', 'name': 'f'}},
          {'toolCall': {'index': 1, 'argumentsDelta': '{}'}},
          {'done': {'reason': 'toolCalls'}},
        ],
        'expect': {'calls': [{'id': 'ok', 'name': 'f', 'argumentsJson': '{}'}], 'assistantToolNames': ['f']},
      },
      {
        'name': 'glm_real_name_preserved',
        'op': 'accum',
        'script': [
          {'toolCall': {'index': 0, 'id': 'a', 'name': 'math_utility'}},
          {'toolCall': {'index': 0, 'name': '', 'argumentsDelta': '{"ac'}},
          {'toolCall': {'index': 0, 'name': '', 'argumentsDelta': 'tion":"add"}'}},
          {'done': {'reason': 'toolCalls'}},
        ],
        'expect': {'calls': [{'id': 'a', 'name': 'math_utility', 'argumentsJson': '{"action":"add"}'}]},
      },
      {
        'name': 'blank_name_discarded',
        'op': 'accum',
        'script': [
          {'toolCall': {'index': 0, 'id': 'bad', 'name': '   '}},
          {'done': {'reason': 'toolCalls'}},
        ],
        'expect': {'calls': []},
      },
      {
        'name': 'missing_name_throws',
        'op': 'accum',
        'script': [
          {'toolCall': {'index': 0, 'id': 'x'}},
          {'done': {'reason': 'toolCalls'}},
        ],
        'expect': {'protocolError': true},
      },
    ],
  };

  final out = File('test/golden/tool_accum_vectors.json');
  out.writeAsStringSync(const JsonEncoder.withIndent('  ').convert(vectors));
  stdout.writeln('written: ${out.path} (${(vectors['cases'] as List).length} cases)');
}
