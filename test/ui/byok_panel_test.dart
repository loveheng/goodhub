/// M4-T5 设置页（原服务大厅）BYOK 云端引擎面板单测（ByokStore 注入假件）：
/// 空态/新增落库（密钥走安全存储）/ 列表渲染与生效中标注 / 编辑（密钥留空
/// 保持已存）/ 置顶切换生效 / 删除（确认弹卡 + 密钥连带清理）。
/// 纪律：同 settings_page_test——store 读写走真实异步，全部经
/// [WidgetTester.runAsync] 让路（settleIo 轮询），断言值先捕获再断言。
library;

import 'dart:io';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:goodhub/core/security/secure_key_value.dart';
import 'package:goodhub/llm/cloud/byok_store.dart';
import 'package:goodhub/llm/cloud/cloud_llm.dart';
import 'package:goodhub/ui/components/panel_error_row.dart';
import 'package:goodhub/ui/sections/byok_section.dart';
import 'package:shared_preferences/shared_preferences.dart';

void main() {
  late Directory tempDir;
  late InMemorySecureKeyValue secure;
  late ByokStore byokStore;

  setUp(() async {
    SharedPreferences.setMockInitialValues({});
    tempDir = await Directory.systemTemp.createTemp('hall_byok_t5');
    secure = InMemorySecureKeyValue();
    byokStore = ByokStore(secure: secure);
  });

  tearDown(() async {
    if (await tempDir.exists()) await tempDir.delete(recursive: true);
  });

  Future<void> settleIo(WidgetTester tester) async {
    for (var i = 0; i < 40; i++) {
      await tester.runAsync(
          () => Future<void>.delayed(const Duration(milliseconds: 50)));
      await tester.pump();
    }
  }

  Future<void> pumpHall(WidgetTester tester) async {
    // 直泵段（2026-11-02 能力中心拍板：BYOK 面板自设置页迁入资源中心
    // 「云端引擎」tab——回归网直泵 section，装配面注入位同构）。
    // 大视口：段表单较长，目标可能在视口外，scrollTo 逐屏找。
    tester.view.physicalSize = const Size(1080, 6000);
    tester.view.devicePixelRatio = 1.0;
    addTearDown(tester.view.reset);
    await tester.pumpWidget(MaterialApp(
      home: Scaffold(
        body: ListView(children: [
          ByokSection(
            store: byokStore,
            onFlash: (_) {},
            errorRowBuilder: panelErrorRow,
          ),
        ]),
      ),
    ));
    await settleIo(tester);
  }

  /// 表单较长，目标可能在视口外——先滚动到可见再点（否则 tap 落空仅告警）。
  /// 面板重排（2026-10-16 六段）后目标常落在 ListView 懒构建视口外：
  /// 已构建 → ensureVisible；未构建 → 先回列表顶部（内容下移）再向下逐屏找。
  /// （finder 只匹配已构建 widget，单向 dragUntilVisible 在目标位于上方时会超时。）
  Future<void> scrollTo(WidgetTester tester, Finder finder) async {
    if (finder.evaluate().isNotEmpty) {
      await tester.ensureVisible(finder);
      await tester.pumpAndSettle();
      return;
    }
    await tester.drag(find.byType(ListView).first, const Offset(0, 600));
    await tester.pumpAndSettle();
    if (finder.evaluate().isNotEmpty) return;
    await tester.dragUntilVisible(
      finder,
      find.byType(ListView).first,
      const Offset(0, -60),
      maxIteration: 50,
    );
    await tester.pumpAndSettle();
  }

  Future<void> tapVisible(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
  }

  Future<void> fillForm(WidgetTester tester,
      {String name = 'DeepSeek 主力',
      String url = 'https://api.deepseek.com',
      String model = 'deepseek-chat',
      String temp = '0.2',
      String key = 'sk-secret-1'}) async {
    await tester.enterText(find.byKey(const Key('byok-field-name')), name);
    await tester.enterText(find.byKey(const Key('byok-field-url')), url);
    await tester.enterText(find.byKey(const Key('byok-field-model')), model);
    await tester.enterText(find.byKey(const Key('byok-field-temp')), temp);
    await tester.enterText(find.byKey(const Key('byok-field-key')), key);
  }

  testWidgets('空态渲染 + 新增模型（profile 落库 + 密钥走安全存储不入 profile）',
      (tester) async {
    await pumpHall(tester);
    // debug 默认测试引擎（用户拍板 2026-11-19）：空配置时注入「默认测试模型」，
    // 空态文案不再出现（release 恒空）。
    expect(find.text('默认测试模型'), findsOneWidget);
    expect(find.text('云端引擎（自带 API Key）'), findsOneWidget,
        reason: 'P1-7：标题去 BYOK 黑话');

    await tester.tap(find.byKey(const Key('byok-new')));
    await tester.pumpAndSettle();
    await fillForm(tester);
    await tapVisible(tester, find.byKey(const Key('byok-create')));
    await settleIo(tester);

    await scrollTo(tester, find.text('DeepSeek 主力'));
    expect(find.byKey(const Key('byok-item-byok-')), findsNothing,
        reason: 'id 动态生成，用文案断言');
    expect(find.text('DeepSeek 主力'), findsOneWidget,
        reason: 'SnackBar 反馈是「✓ 已添加 …」，与条目名精确区分');

    List<ByokProfile> saved = const [];
    String? storedKey;
    await tester.runAsync(() async {
      saved = await byokStore.load();
      storedKey = await byokStore.apiKey(saved.last.id);
    });
    // debug 默认测试引擎在场（空配置注入）→ 新增 profile 落库为第二条。
    expect(saved.length, 2, reason: 'debug 默认测试模型 + 新增');
    expect(saved.last.model, 'deepseek-chat');
    expect(saved.last.temperature, 0.2);
    expect(storedKey, 'sk-secret-1', reason: '密钥进安全存储');
    expect(saved.last.toJson().toString(), isNot(contains('sk-secret')),
        reason: '密钥纪律：profile 明文不含密钥');
  });

  testWidgets('生效中标注首位 + 置顶切换（装配取首位的 UI 对齐）', (tester) async {
    await tester.runAsync(() async {
      final a = const ByokProfile(
          id: 'p_a',
          name: 'A',
          protocol: CloudProtocol.openaiCompatible,
          baseUrl: 'https://a',
          model: 'm-a');
      final b = const ByokProfile(
          id: 'p_b',
          name: 'B',
          protocol: CloudProtocol.anthropic,
          baseUrl: 'https://b',
          model: 'm-b');
      await byokStore.save([a, b]);
      await byokStore.setApiKey('p_a', 'sk-a');
    });
    await pumpHall(tester);

    expect(find.byKey(const Key('byok-item-p_a')), findsOneWidget);
    expect(find.byKey(const Key('byok-item-p_b')), findsOneWidget);
    expect(find.text('生效中'), findsOneWidget, reason: '仅首位标注');
    expect(find.byKey(const Key('byok-top-p_a')), findsNothing,
        reason: '首位无置顶钮');
    expect(find.textContaining('已存密钥'), findsOneWidget);
    expect(find.textContaining('未存密钥'), findsOneWidget,
        reason: 'p_b 无密钥给警示');

    await tapVisible(tester, find.byKey(const Key('byok-top-p_b')));
    await settleIo(tester);

    List<ByokProfile> saved = const [];
    await tester.runAsync(() async => saved = await byokStore.load());
    expect(saved.map((p) => p.id).toList(), ['p_b', 'p_a'],
        reason: '置顶即切换生效配置');
  });

  testWidgets('编辑保存：字段更新 + 密钥留空保持已存（不误清）', (tester) async {
    await tester.runAsync(() async {
      await byokStore.save([const ByokProfile(
          id: 'p_a',
          name: 'A',
          protocol: CloudProtocol.openaiCompatible,
          baseUrl: 'https://a',
          model: 'm-a')]);
      await byokStore.setApiKey('p_a', 'sk-keep');
    });
    await pumpHall(tester);

    await tester.tap(find.byKey(const Key('byok-edit-p_a')));
    await tester.pumpAndSettle();
    expect(find.byKey(const Key('byok-edit-form')), findsOneWidget);
    await tester.enterText(find.byKey(const Key('byok-field-model')), 'm-a2');
    // byok-field-key 留空 = 保持已存密钥
    await tapVisible(tester, find.byKey(const Key('byok-save')));
    await settleIo(tester);

    List<ByokProfile> saved = const [];
    String? key;
    await tester.runAsync(() async {
      saved = await byokStore.load();
      key = await byokStore.apiKey('p_a');
    });
    expect(saved.single.model, 'm-a2');
    expect(key, 'sk-keep', reason: '留空不误清已存密钥');
  });

  testWidgets('删除：确认弹卡 → 落库移除 + 孤儿密钥连带清理', (tester) async {
    await tester.runAsync(() async {
      await byokStore.save([const ByokProfile(
          id: 'p_a',
          name: 'A',
          protocol: CloudProtocol.openaiCompatible,
          baseUrl: 'https://a',
          model: 'm-a')]);
      await byokStore.setApiKey('p_a', 'sk-doomed');
    });
    await pumpHall(tester);

    await tester.tap(find.byKey(const Key('byok-del-p_a')));
    await tester.pumpAndSettle();
    expect(find.textContaining('其已存密钥将一并清除'), findsOneWidget);
    await tapVisible(tester, find.widgetWithText(FilledButton, '删除'));
    await settleIo(tester);

    List<ByokProfile> saved = const [];
    String? orphanKey;
    await tester.runAsync(() async {
      saved = await byokStore.load();
      orphanKey = await byokStore.apiKey('p_a');
    });
    expect(saved, isEmpty);
    expect(orphanKey, isNull, reason: 'save 连带清理防孤儿密钥');
  });

  testWidgets('防呆：Base URL 缺失不落库', (tester) async {
    await pumpHall(tester);
    await tester.tap(find.byKey(const Key('byok-new')));
    await tester.pumpAndSettle();
    await tester.enterText(find.byKey(const Key('byok-field-name')), '残缺');
    await tester.enterText(find.byKey(const Key('byok-field-model')), 'm');
    await tester.enterText(find.byKey(const Key('byok-field-key')), 'sk-x');
    await tester.tap(find.byKey(const Key('byok-create')));
    await settleIo(tester);

    List<ByokProfile> saved = const [];
    await tester.runAsync(() async => saved = await byokStore.load());
    // debug 默认测试引擎在场：残缺表单不落库，load 仅返回注入的默认 profile。
    expect(saved.single.id, 'byok-default-test');
  });
}
