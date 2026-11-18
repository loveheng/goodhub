/// 端侧就绪事件重放的回归钉（release 真机「端侧重载中…」死锁）。
///
/// 事故链：readyGate 经 onEngineDied/onProcessDied 作废后，AIDL 连接仍在
/// （engine != null）时不会再触发 onServiceConnected，旧实现只在握手处发一次
/// onEngineReady → waitReady(10s) 恒超时 → 后台装载按 120s 封顶退避无限重试，
/// Dart loadState 恒为 loading，UI 永久显示「端侧重载中…」。
///
/// 两道钉子：
/// ① 运行时——死亡事件作废后，bind 重放补发的 onEngineReady 必须重新放行；
/// ② 源码面——Kotlin 两处发事件均走 invokeOnMain，Dart 消费面重放幂等。
library;

import 'dart:io' as io;

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:goodhub/llm/on_device_engine.dart';
import 'package:goodhub/llm/on_device_engine_binding.dart';

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test('noteGone 后 bind 重放补发 onEngineReady → waitReady 重新放行', () async {
    final messenger =
        TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
    messenger.setMockMethodCallHandler(
        OnDeviceEngineBinding.channel, (_) async => null);
    addTearDown(() => messenger.setMockMethodCallHandler(
        OnDeviceEngineBinding.channel, null));

    Future<void> dispatch(MethodCall call) => messenger.handlePlatformMessage(
          OnDeviceEngineBinding.channel.name,
          const StandardMethodCodec().encodeMethodCall(call),
          (_) {},
        );

    final binding = OnDeviceEngineBinding();
    await binding.bind(); // 注册 Dart 侧 MethodCallHandler
    await dispatch(const MethodCall('onEngineReady', 0));
    expect(
        await binding.waitReady(timeout: const Duration(milliseconds: 200)),
        EngineStatus.ready);

    await dispatch(const MethodCall('onProcessDied', null));
    expect(binding.readyGate.isReady, isFalse);

    // 模拟 Kotlin「bind 重放」：initEngine(replay) 成功后补发就绪事件。
    await binding.bind();
    await dispatch(const MethodCall('onEngineReady', 2));
    expect(
        await binding.waitReady(timeout: const Duration(milliseconds: 200)),
        EngineStatus.assetMissing);
  });

  test('源码护栏：握手与 bind 重放均经 invokeOnMain 发就绪事件', () {
    final kt = io.File(
            'android/app/src/main/kotlin/com/zzh/goodhub/EngineServiceBridge.kt')
        .readAsStringSync();
    final emits = RegExp.escape('invokeOnMain("onEngineReady", status)');
    expect(RegExp(emits).allMatches(kt).length, 2,
        reason: 'onServiceConnected 握手 + bind 重放各一处，缺一即回退死锁');
    expect(kt.contains('channel?.invokeMethod("onEngineReady"'), isFalse,
        reason: '跨线程直接 invokeMethod 会丢消息，须统一走 invokeOnMain');
  });

  test('源码护栏：Dart 就绪事件重放幂等且不污染驻留账本', () {
    final dart = io.File('lib/llm/on_device_engine_binding.dart')
        .readAsStringSync();
    expect(dart.contains('if (!readyGate.isReady)'), isTrue);
    expect(dart.contains('readyGate.noteReady(ordinal)'), isTrue);
  });
}
