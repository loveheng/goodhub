/// P0 黄金向量执行器 · hybrid 路由判定（设计稿 native-migration.md §3 P0）。
///
/// 消费 test/golden/hybrid_route_vectors.json：
/// - op=eviction_died：EngineDied 归因过滤纯函数对拍（eviction 生命周期分码
///   不记坏后端记忆——内存 lessons › engine-load 同族契约）。
/// - op=route_probes：collectHybridRouteProbes 决策快照（onDevice=null 剪枝
///   掉前台/驻留/内存探针面，向量只钉 offline/gate/preferOnDevice 决策公式）。
/// 铁律：向量 expect 为只读契约——红=实现漂移或转录错误，禁改向量迁就。
library;

import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:goodhub/coordinator/degradation_controller.dart';
import 'package:goodhub/coordinator/hybrid_cloud_engine.dart';
import 'package:goodhub/coordinator/hybrid_route_probes.dart';
import 'package:goodhub/llm/cloud/cloud_llm.dart';

Future<Map<String, dynamic>> collectRouteSnapshot(Map<String, dynamic> c) async {
  final controller = DegradationController();
  final failures = (c['serverFailures'] ?? 0) as int;
  for (var i = 0; i < failures; i++) {
    controller.reportServerError(500);
  }
  final probes = await collectHybridRouteProbes(
    request: const CloudChatRequest(messages: [UserMessage('u')]),
    controller: controller,
    onDevice: null,
    enableCapable: null,
    preferOnDevice: (c['preferOnDevice'] ?? false) as bool,
    isForegroundProbe: null,
    isOfflineProbe: c.containsKey('offline')
        ? () async => c['offline'] as bool
        : (c['offlineThrows'] as bool? ?? false)
            ? () async => throw Exception('探针炸了')
            : null,
    deviceTierGate: c['gate'] != null
        ? () async => (
              pass: (c['gate'] as Map<String, dynamic>)['pass'] as bool,
              reason: (c['gate'] as Map<String, dynamic>)['reason'] as String,
            )
        : (c['gateThrows'] as bool? ?? false)
            ? () async => throw Exception('探针炸了')
            : null,
    deviceToolPolicy: null,
    onDeviceModelResolver: null,
    availMemProbe: null,
    quotaChecker: null,
  );
  return {
    'offline': probes.offline,
    'wantDevice': probes.wantDevice,
    'gatePass': probes.gate.pass,
    'gateUnknown': probes.gate.unknown,
    'deviceCold': probes.deviceCold,
    'foreground': probes.foreground,
  };
}

void main() {
  final vectors = jsonDecode(
    File('test/golden/hybrid_route_vectors.json').readAsStringSync(),
  ) as Map<String, dynamic>;
  final cases = (vectors['cases'] as List).cast<Map<String, dynamic>>();

  group('golden hybrid route · eviction_died', () {
    for (final c in cases.where((c) => c['family'] == 'eviction_died')) {
      test(c['reason'] as String, () {
        expect(
          evictionLifecycleDied(c['reason'] as String),
          c['died'] as bool,
        );
      });
    }
  });

  group('golden hybrid route · route_probes', () {
    for (final c in cases.where((c) => c['family'] == 'route_probes')) {
      test(c['name'] as String, () async {
        final snap = await collectRouteSnapshot(c);
        final expectWantDevice = switch (c) {
          {'offline': true} => true,
          {'preferOnDevice': true} => true,
          {'serverFailures': _} when (c['serverFailures'] as int) >= 2 => true,
          _ => false,
        };
        expect(snap['wantDevice'], expectWantDevice);
        expect(snap['offline'], c['offline'] ?? false);
        // gate 为 advisory：不拦截路由，只留痕（unknown=重试后仍失败）。
        if (c['gate'] != null) {
          expect(snap['gatePass'], false);
          expect(snap['gateUnknown'], false);
        }
        if (c['gateThrows'] == true) {
          // 2026-11-18 用户裁决 [P0-8/1]：修实现对齐注释语义——重试仍失败 =
          // unknown 如实留痕（pass=false/unknown=true）。向量随契约修订更新。
          expect(snap['gatePass'], false);
          expect(snap['gateUnknown'], true);
        }
        // onDevice=null 剪枝面：deviceCold 恒真、foreground 恒假。
        expect(snap['deviceCold'], true);
        expect(snap['foreground'], false);
      });
    }
  });
}
