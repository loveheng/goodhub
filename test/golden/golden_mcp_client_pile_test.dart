// 双客户端连桩对拍 Dart 侧（P2｜4，G1 判据）：仓根 test/golden/
// mcp_client_pile_vectors.json 单副本桩脚本喂 Dart McpClient，事件流与
// Kotlin McpClientCore 逐位对拍（handshake/progress_sse/reverse_request/
// subscription_replay 四族）。
import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

import 'package:goodhub/mcp/mcp_client.dart';
import 'package:goodhub/mcp/transport/mcp_transport.dart';
import 'package:goodhub/mcp/server_capabilities.dart';
import 'package:goodhub/core/errors/mcp_error.dart';

/// 桩传输：按 pile 脚本顺序回放响应，记录全部发送帧。
class ScriptedTransport implements McpTransport {
  ScriptedTransport(List<Map<String, dynamic>> scripts)
      : _scripts = scripts.map((s) => (s['status'] as int, s['body'] as String)).toList();

  final List<(int, String)> _scripts;
  final sent = <String>[];

  (int, String) _next() {
    if (_scripts.isEmpty) throw StateError('no scripted send');
    return _scripts.removeAt(0);
  }

  @override
  Future<TransportResponse> send(String requestBody) async {
    sent.add(requestBody);
    final (status, body) = _next();
    return TransportResponse(statusCode: status, contentType: 'application/json', body: body);
  }

  @override
  Future<StreamedTransportResponse> sendStream(String requestBody) async {
    sent.add(requestBody);
    final (status, body) = _next();
    final sep = body.indexOf('|');
    final contentType = sep < 0 ? 'application/json' : body.substring(0, sep);
    final payload = sep < 0 ? body : body.substring(sep + 1);
    return StreamedTransportResponse(
      statusCode: status,
      contentType: contentType,
      lines: Stream.fromIterable(const LineSplitter().convert(payload)),
    );
  }

  @override
  Future<StreamedTransportResponse> getStream() async {
    throw UnsupportedError('getStream not scripted');
  }

  @override
  void close() {}
}

Future<Map<String, dynamic>> runCase(Map<String, dynamic> c) async {
  final transport = ScriptedTransport(
    (c['sends'] as List).cast<Map<String, dynamic>>(),
  );
  final client = McpClient(transport);
  final progress = <int>[];
  final out = <String, dynamic>{};
  ServerCapabilities? caps;

  Future<void> body() async {
    caps = await client.negotiate();
    for (final op in (c['ops'] as List?)?.cast<Map<String, dynamic>>() ?? const []) {
      switch (op['op']) {
        case 'subscribe':
          await client.subscribeResource(op['uri'] as String);
        case 'subscribeForce':
          await client.subscribeResource(op['uri'] as String, force: true);
      }
    }
    final family = c['family'];
    if (family == 'progress_sse' || family == 'reverse_request') {
      final result = await client.callWithProgress(
        'tools/call',
        params: {},
        onProgress: (p) => progress.add(p is Map ? (p['p'] as int? ?? 0) : 0),
      );
      out['resultField'] =
          result is Map ? ((result['done'] ?? result['ok']) as int? ?? 0) : 0;
    }
  }

  try {
    await body();
  } on McpException catch (e) {
    out['errorContains'] = e.message;
  }

  if (caps != null) {
    out['capsProtocolVersion'] = caps!.protocolVersion;
    out['hasTools'] = caps!.hasTools;
    out['serverName'] = caps!.serverName;
  }
  out['progressCount'] = progress.length;
  for (final f in transport.sent) {
    if (f.contains('-32601')) out['postedErrorContains'] = '-32601';
  }
  if (client.subscribedUris.isNotEmpty) {
    out['subscribed'] = client.subscribedUris.toList();
  }
  return out;
}

void main() {
  test('双客户端连桩对拍：Dart McpClient 四族桩脚本逐位对拍', () async {
    final root =
        jsonDecode(await File('test/golden/mcp_client_pile_vectors.json').readAsString())
            as Map<String, dynamic>;
    for (final caseEl in root['cases'] as List) {
      final c = caseEl as Map<String, dynamic>;
      final expected = (c['expect'] as Map<String, dynamic>?) ?? const {};
      final actual = await runCase(c);
      expected.forEach((k, v) {
        if (k == 'errorContains' || k == 'postedErrorContains') {
          expect((actual[k] as String?)?.contains(v as String) ?? false, isTrue,
              reason: '$k: ${actual[k]}');
        } else {
          expect(actual[k], v, reason: '${c['name']}/$k');
        }
      });
    }
  });
}
