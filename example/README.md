# Flutter Downloader Compat Example

This example demonstrates all core features of `flutter_downloader_compat`.
For the full runnable Flutter sample application, see
[`example/lib/main.dart`](lib/main.dart) and
[`example/lib/home_page.dart`](lib/home_page.dart).

## 1. Initialize the plugin

Call `FlutterDownloader.initialize()` once during app startup before invoking any
other plugin method:

```dart
import 'package:flutter/material.dart';
import 'package:flutter_downloader_compat/flutter_downloader_compat.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();

  // Set debug: true during development to inspect native logs.
  // Keep ignoreSsl: false in production.
  await FlutterDownloader.initialize(
    debug: true,
    ignoreSsl: false,
  );

  runApp(const MaterialApp(home: DownloadExamplePage()));
}
```

## 2. Complete usage example

Below is a complete page showing isolate callback setup, starting downloads
(private or public storage), pause/resume, cancel/cancel all, retry, open,
remove, and reloading tasks across app lifecycle transitions:

```dart
import 'dart:io';
import 'dart:isolate';
import 'dart:ui';

import 'package:flutter/material.dart';
import 'package:flutter_downloader_compat/flutter_downloader_compat.dart';
import 'package:path_provider/path_provider.dart';

const String _portName = 'downloader_send_port';

/// Background isolate callback.
///
/// Must be a top-level (or static) function annotated with
/// `@pragma('vm:entry-point')` so tree shaking does not strip it in release
/// builds (especially on Flutter 3.29+ / Dart 3.7+).
/// If you use a `static` method inside a class, annotate both the class and
/// the method with `@pragma('vm:entry-point')`.
@pragma('vm:entry-point')
void downloadCallback(String id, int status, int progress) {
  final SendPort? send = IsolateNameServer.lookupPortByName(_portName);
  send?.send(<dynamic>[id, status, progress]);
}

class DownloadExamplePage extends StatefulWidget {
  const DownloadExamplePage({super.key});

  @override
  State<DownloadExamplePage> createState() => _DownloadExamplePageState();
}

class _DownloadExamplePageState extends State<DownloadExamplePage>
    with WidgetsBindingObserver {
  final ReceivePort _port = ReceivePort();
  List<DownloadTask> _tasks = <DownloadTask>[];
  bool _saveInPublicStorage = false;
  String? _savedDir;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _bindBackgroundIsolate();
    FlutterDownloader.registerCallback(downloadCallback, step: 1);
    _initStorageAndLoadTasks();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    IsolateNameServer.removePortNameMapping(_portName);
    _port.close();
    super.dispose();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    // Sync persisted task states when returning to the foreground.
    if (state == AppLifecycleState.resumed) {
      _loadTasks();
    }
  }

  void _bindBackgroundIsolate() {
    final bool registered = IsolateNameServer.registerPortWithName(
      _port.sendPort,
      _portName,
    );
    if (!registered) {
      IsolateNameServer.removePortNameMapping(_portName);
      _bindBackgroundIsolate();
      return;
    }

    _port.listen((dynamic data) {
      final list = data as List<dynamic>;
      final taskId = list[0] as String;
      final status = DownloadTaskStatus.fromInt(list[1] as int);
      final progress = list[2] as int;

      if (!mounted) return;
      final index = _tasks.indexWhere((task) => task.taskId == taskId);
      if (index == -1) {
        _loadTasks();
        return;
      }

      setState(() {
        final current = _tasks[index];
        _tasks[index] = DownloadTask(
          taskId: current.taskId,
          status: status,
          progress: progress,
          url: current.url,
          filename: current.filename,
          savedDir: current.savedDir,
          timeCreated: current.timeCreated,
          allowCellular: current.allowCellular,
        );
      });
    });
  }

  Future<void> _initStorageAndLoadTasks() async {
    final dir = await getApplicationDocumentsDirectory();
    if (!dir.existsSync()) {
      await dir.create(recursive: true);
    }
    _savedDir = dir.path;
    await _loadTasks();
  }

  /// Loads all persisted download tasks from SQLite.
  Future<void> _loadTasks() async {
    final tasks = await FlutterDownloader.loadTasks();
    if (!mounted || tasks == null) return;
    setState(() {
      _tasks = tasks;
    });
  }

  /// Starts a new download task.
  ///
  /// When [saveInPublicStorage] is `true` on Android 10+, files are written to
  /// the public Downloads folder via `MediaStore` and [savedDir] is ignored.
  Future<void> _startDownload() async {
    final savedDir = _savedDir;
    if (savedDir == null) return;

    final taskId = await FlutterDownloader.enqueue(
      url:
          'https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4',
      savedDir: savedDir,
      headers: const {'Accept': '*/*'},
      showNotification: true,
      openFileFromNotification: true,
      saveInPublicStorage: _saveInPublicStorage,
      allowCellular: true,
    );

    if (taskId != null) {
      await _loadTasks();
    }
  }

  /// Pauses an active download while preserving partial data.
  Future<void> _pauseDownload(String taskId) async {
    await FlutterDownloader.pause(taskId: taskId);
  }

  /// Resumes a paused download and updates the tracked task ID.
  ///
  /// Works for both app-private storage and Android 10+ `MediaStore` public
  /// storage when the server supports HTTP `Range` requests.
  Future<void> _resumeDownload(String taskId) async {
    final newTaskId = await FlutterDownloader.resume(taskId: taskId);
    if (newTaskId != null) {
      await _loadTasks();
    }
  }

  /// Cancels an individual active or enqueued download task.
  Future<void> _cancelDownload(String taskId) async {
    await FlutterDownloader.cancel(taskId: taskId);
  }

  /// Cancels all currently enqueued or running download tasks.
  Future<void> _cancelAllDownloads() async {
    await FlutterDownloader.cancelAll();
    await _loadTasks();
  }

  /// Retries a failed or canceled task and assigns a new task ID.
  Future<void> _retryDownload(String taskId) async {
    final newTaskId = await FlutterDownloader.retry(taskId: taskId);
    if (newTaskId != null) {
      await _loadTasks();
    }
  }

  /// Opens a completed download with an installed app on the device.
  Future<void> _openDownloadedFile(String taskId) async {
    final opened = await FlutterDownloader.open(taskId: taskId);
    if (!opened && mounted) {
      ScaffoldMessenger.of(context).showSnackBar(
        const SnackBar(content: Text('No app available to open this file')),
      );
    }
  }

  /// Removes a task record and optionally deletes the file from storage.
  Future<void> _removeDownload(String taskId) async {
    await FlutterDownloader.remove(
      taskId: taskId,
      shouldDeleteContent: true,
    );
    await _loadTasks();
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('Flutter Downloader Example'),
        actions: [
          IconButton(
            onPressed: _loadTasks,
            icon: const Icon(Icons.refresh),
            tooltip: 'Reload tasks',
          ),
          IconButton(
            onPressed: _cancelAllDownloads,
            icon: const Icon(Icons.cancel_presentation),
            tooltip: 'Cancel all active tasks',
          ),
        ],
      ),
      body: Column(
        children: [
          if (Platform.isAndroid)
            SwitchListTile(
              value: _saveInPublicStorage,
              onChanged: (value) {
                setState(() => _saveInPublicStorage = value);
              },
              title: const Text('Save in public storage'),
              subtitle: Text(
                _saveInPublicStorage
                    ? 'Public Downloads folder (MediaStore)'
                    : 'Private app directory',
              ),
            ),
          Expanded(
            child: ListView.builder(
              itemCount: _tasks.length,
              itemBuilder: (context, index) {
                final task = _tasks[index];
                return ListTile(
                  title: Text(task.filename ?? task.url),
                  subtitle: Text('${task.status.name} (${task.progress}%)'),
                  onTap: task.status == DownloadTaskStatus.complete
                      ? () => _openDownloadedFile(task.taskId)
                      : null,
                  trailing: _buildActions(task),
                );
              },
            ),
          ),
        ],
      ),
      floatingActionButton: FloatingActionButton(
        onPressed: _startDownload,
        child: const Icon(Icons.download),
      ),
    );
  }

  Widget _buildActions(DownloadTask task) {
    switch (task.status) {
      case DownloadTaskStatus.enqueued:
        return IconButton(
          onPressed: () => _cancelDownload(task.taskId),
          icon: const Icon(Icons.cancel),
        );
      case DownloadTaskStatus.running:
        return Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            IconButton(
              onPressed: () => _pauseDownload(task.taskId),
              icon: const Icon(Icons.pause),
            ),
            IconButton(
              onPressed: () => _cancelDownload(task.taskId),
              icon: const Icon(Icons.cancel),
            ),
          ],
        );
      case DownloadTaskStatus.paused:
        return Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            IconButton(
              onPressed: () => _resumeDownload(task.taskId),
              icon: const Icon(Icons.play_arrow),
            ),
            IconButton(
              onPressed: () => _removeDownload(task.taskId),
              icon: const Icon(Icons.delete),
            ),
          ],
        );
      case DownloadTaskStatus.failed:
      case DownloadTaskStatus.canceled:
        return Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            IconButton(
              onPressed: () => _retryDownload(task.taskId),
              icon: const Icon(Icons.refresh),
            ),
            IconButton(
              onPressed: () => _removeDownload(task.taskId),
              icon: const Icon(Icons.delete),
            ),
          ],
        );
      case DownloadTaskStatus.complete:
      case DownloadTaskStatus.undefined:
        return IconButton(
          onPressed: () => _removeDownload(task.taskId),
          icon: const Icon(Icons.delete),
        );
    }
  }
}
```

## 3. Query tasks with raw SQL

You can filter stored download tasks with `loadTasksWithRawQuery()`. Always use
`SELECT *` and avoid concatenating untrusted user input into the query:

```dart
final List<DownloadTask>? completedTasks =
    await FlutterDownloader.loadTasksWithRawQuery(
  query: 'SELECT * FROM task WHERE status = 3',
);
```
