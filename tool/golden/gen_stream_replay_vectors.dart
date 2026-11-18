/// P0 黄金向量生成器 · 流式事件重放（设计稿 native-migration.md §3 P0）。
///
/// 镜像源：test/coordinator/agent_loop_golden_test.dart 四切片（Happy/Abort/Reject/Watchdog）
/// 的 `_render` 归一化快照。纪律（lessons › golden-镜像）：expect 值与源测试断言**逐字**
/// 核对后转录，仅看终态不放行；本文件重复运行字节一致（全常量、无时钟/随机源）。
///
/// 运行：flutter test tool/golden/gen_stream_replay_vectors.dart
library;

import 'dart:convert';
import 'dart:io';

/// 与源测试 `_render` 逐字对应的快照渲染（向量的 expect 由它产出，执行器侧同构复刻）。
String renderAgentLoopEvent(Map<String, dynamic> e) {
  if (e['text'] is String) return 'text:${e['text']}';
  switch (e['t'] as String) {
    case 'think':
      return 'think';
    case 'started':
      return 'started:${e['name']}';
    case 'progress':
      return 'progress';
    case 'finished':
      return 'finished:${e['name']}|${e['result']}|err=${e['isError']}';
    case 'done':
      return 'done:turns=${e['turns']},reason=${e['reason']},text=${e['text']}';
    default:
      throw UnsupportedError('未知事件形态: $e');
  }
}

void main() {
  final vectors = {
    'rules': {
      'op': 'replay',
      'snapshot': '顺序敏感；渲染规则=text:<delta> | think | started:<tool> | progress | finished:<tool>|<result>|err=<bool> | done:turns=<n>,reason=<reason>,text=<text>',
      'abort': 'abortAfterToolExecutionIndex>0 时，执行器第 index 个调用返回前触发 abort（镜像源测试 beforeReturn 钩子）',
      'parity': '期望值转录自 test/coordinator/agent_loop_golden_test.dart 与 agent_loop_test.dart 事件流可观测用例，逐字一致',
      'executor_throw': 'executorThrowMessage 非空 → 执行器首次执行抛 Exception(msg)，回填 content=「工具执行失败: Exception: <msg>」（AgentLoop 包装前缀，实测固化）；Kotlin 重放侧按各自异常类型映射并对齐包装前缀（P0｜8 边界候选）',
      'progress_emit': 'executorEmitProgress 在第 executeIndex 个执行调用返回前发射 loop.emitToolProgress(name,current,total,message)；名字与活跃调用不匹配的帧由 loop 丢弃',
      'abort_in_stream': '流脚本元素 {"abort":true} 触发 loop.abort()，其后引擎事件照常产生、由 loop 丢弃（断流结算语义）',
      'exception': 'expectException=InferenceException 时断言 run() 抛该型且 engineCalls 计数一致（步数墙耗尽）',
      'breaker': 'breakerReports=熔断排查卡触发次数负/正断言（Reject 切片源断言 reports 为空；Watchdog 源断言 reports.length==1）',
    },
    'cases': [
      {
        'name': 'happy_tool_round',
        'op': 'replay',
        'engineScript': [
          [
            {'toolCall': {'id': 'call_1', 'name': 'good__a'}},
            {'done': 'toolCalls'},
          ],
          [
            {'text': '完成'},
            {'done': 'stop'},
          ],
        ],
        'executorResults': [
          {'content': 'r1', 'isError': false},
        ],
        'expect': {'snapshot': ['started:good__a', 'finished:good__a|r1|err=false', 'text:完成', 'done:turns=2,reason=stop,text=完成'], 'engineCalls': 2},
      },
      {
        'name': 'abort_mid_tool',
        'op': 'replay',
        'abortAfterToolExecutionIndex': 0,
        'engineScript': [
          [
            {'toolCall': {'id': 'call_1', 'name': 'good__a'}},
            {'done': 'toolCalls'},
          ],
        ],
        'executorResults': [
          {'content': 'r1', 'isError': false},
        ],
        'expect': {'snapshot': ['started:good__a', 'finished:good__a|r1|err=false', 'done:turns=1,reason=stop,text='], 'engineCalls': 1},
      },
      {
        'name': 'reject_structured_backfill',
        'op': 'replay',
        'engineScript': [
          [
            {'toolCall': {'id': 'call_1', 'name': 'good__a'}},
            {'done': 'toolCalls'},
          ],
          [
            {'text': '收到拒绝，不再调用'},
            {'done': 'stop'},
          ],
        ],
        'executorResults': [
          {'content': '{"status":"user_rejected","reason":"用户拒绝"}', 'isError': false},
        ],
        'expect': {
          'snapshot': [
            'started:good__a',
            'finished:good__a|{"status":"user_rejected","reason":"用户拒绝"}|err=false',
            'text:收到拒绝，不再调用',
            'done:turns=2,reason=stop,text=收到拒绝，不再调用',
          ],
          'engineCalls': 2,
          'breakerReports': 0,
        },
      },
      {
        'name': 'watchdog_breaker_manual_takeover',
        'op': 'replay',
        'breakerThreshold': 2,
        'manualResultForBreaker': '人工接管结果',
        'engineScript': [
          [
            {'toolCall': {'id': 'call_1', 'name': 'good__a'}},
            {'done': 'toolCalls'},
          ],
          [
            {'toolCall': {'id': 'call_2', 'name': 'good__a'}},
            {'done': 'toolCalls'},
          ],
          [
            {'text': '已接管'},
            {'done': 'stop'},
          ],
        ],
        'executorResults': [
          {'content': 'boom-1', 'isError': true},
          {'content': 'boom-2', 'isError': true},
          {'content': '人工接管结果', 'isError': false},
        ],
        'expect': {
          'snapshot': [
            'started:good__a',
            'finished:good__a|boom-1|err=true',
            'started:good__a',
            'finished:good__a|人工接管结果|err=false',
            'text:已接管',
            'done:turns=3,reason=stop,text=已接管',
          ],
          'engineCalls': 3,
          'breakerReports': 1,
        },
      },
      {
        'name': 'pure_text_single_round',
        'op': 'replay',
        'engineScript': [
          [
            {'text': '你好'},
            {'done': 'stop'},
          ],
        ],
        'executorResults': [],
        'expect': {'snapshot': ['text:你好', 'done:turns=1,reason=stop,text=你好'], 'engineCalls': 1},
      },
      {
        'name': 'tool_executor_throw_continue',
        'op': 'replay',
        'executorThrowMessage': '炸了',
        'engineScript': [
          [
            {'toolCall': {'id': 'call_1', 'name': 'f'}},
            {'done': 'toolCalls'},
          ],
          [
            {'text': 'done'},
            {'done': 'stop'},
          ],
        ],
        'executorResults': [],
        'expect': {
          'snapshot': [
            'started:f',
            'finished:f|工具执行失败: Exception: 炸了|err=true',
            'text:done',
            'done:turns=2,reason=stop,text=done',
          ],
          'engineCalls': 2,
        },
      },
      {
        'name': 'step_wall_max_turns',
        'op': 'replay',
        'maxTurns': 2,
        'expectException': 'InferenceException',
        'engineScript': [
          [
            {'toolCall': {'id': 'c1', 'name': 'f'}},
            {'done': 'toolCalls'},
          ],
          [
            {'toolCall': {'id': 'c2', 'name': 'f'}},
            {'done': 'toolCalls'},
          ],
          [
            {'toolCall': {'id': 'c3', 'name': 'f'}},
            {'done': 'toolCalls'},
          ],
        ],
        'executorResults': [
          {'content': 'r1', 'isError': false},
          {'content': 'r1', 'isError': false},
        ],
        'expect': {
          'snapshot': [
            'started:f',
            'finished:f|r1|err=false',
            'started:f',
            'finished:f|r1|err=false',
          ],
          'engineCalls': 2,
        },
      },
      {
        'name': 'progress_bridge_name_filter',
        'op': 'replay',
        'executorEmitProgress': [
          {'executeIndex': 0, 'name': 'slow_tool', 'current': 0, 'total': 1, 'message': '开始'},
          {'executeIndex': 0, 'name': 'slow_tool', 'current': 1, 'total': 1, 'message': '请求宿主推理中'},
          {'executeIndex': 0, 'name': 'other_tool', 'current': 9, 'total': 9, 'message': null},
        ],
        'engineScript': [
          [
            {'toolCall': {'id': 'c1', 'name': 'slow_tool'}},
            {'done': 'toolCalls'},
          ],
          [
            {'text': '完成'},
            {'done': 'stop'},
          ],
        ],
        'executorResults': [
          {'content': 'r1', 'isError': false},
        ],
        'expect': {
          'snapshot': [
            'started:slow_tool',
            'progress',
            'progress',
            'finished:slow_tool|r1|err=false',
            'text:完成',
            'done:turns=2,reason=stop,text=完成',
          ],
          'engineCalls': 2,
        },
      },
      {
        'name': 'abort_tool_boundary_two_rounds',
        'op': 'replay',
        'abortAfterToolExecutionIndex': 0,
        'engineScript': [
          [
            {'toolCall': {'id': 'c1', 'name': 'f'}},
            {'done': 'toolCalls'},
          ],
          [
            {'toolCall': {'id': 'c2', 'name': 'f'}},
            {'done': 'toolCalls'},
          ],
        ],
        'executorResults': [
          {'content': 'r1', 'isError': false},
        ],
        'expect': {'snapshot': ['started:f', 'finished:f|r1|err=false', 'done:turns=1,reason=stop,text='], 'engineCalls': 1},
      },
      {
        'name': 'abort_mid_engine_stream',
        'op': 'replay',
        'engineScript': [
          [
            {'text': '部分'},
            {'abort': true},
            {'text': '不该出现的尾巴'},
            {'done': 'stop'},
          ],
        ],
        'executorResults': [],
        'expect': {'snapshot': ['text:部分', 'done:turns=1,reason=stop,text=部分'], 'engineCalls': 1},
      },
    ],
  };

  // Watchdog 快照自检：源测试断言 contains('finished:good__a|人工接管结果|err=false')
  // 且 reports=1——熔断后第二次调用直接回填人工结果（不产生 boom-2 finished），
  // 与上方 expect 逐字一致即通过；失配=生成器转录错误，禁止改向量迁就实现。
  final watchdog = (vectors['cases'] as List).last as Map<String, dynamic>;
  final snap = (watchdog['expect'] as Map<String, dynamic>)['snapshot'] as List;
  assert(snap.any((s) => s == 'finished:good__a|人工接管结果|err=false'));
  assert(!snap.any((s) => (s as String).contains('boom-2')));

  final out = File('test/golden/stream_replay_vectors.json');
  out.writeAsStringSync(const JsonEncoder.withIndent('  ').convert(vectors));
  stdout.writeln('written: ${out.path} (${(vectors['cases'] as List).length} cases)');
}
