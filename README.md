
# Flutter Downloader Compat

[![Pub Version](https://img.shields.io/pub/v/flutter_downloader_compat.svg)](https://pub.dev/packages/flutter_downloader_compat)
[![License](https://img.shields.io/badge/license-BSD--3--Clause-blue.svg)](LICENSE)

A Flutter plugin for creating and managing background download tasks on Android
and iOS, updated for compatibility with modern Android build tools.

This package is an independent fork of
[flutter_downloader](https://github.com/fluttercommunity/flutter_downloader),
based on version `1.12.1`.

It uses [WorkManager][work_manager] on Android and
[NSURLSessionDownloadTask][url_session_download_task] on iOS to manage
background download tasks.

## Why this fork?

This fork focuses on maintaining compatibility with modern Flutter and Android
development environments while preserving the original download functionality
and public API.

### Compatibility improvements

- Android Gradle Plugin (AGP) 9 compatibility.
- Gradle 9 compatibility.
- Support for Built-in Kotlin.
- Retained compatibility configuration for AGP 8.
- Java 17 and Kotlin JVM 17 compilation targets.
- Updated `ktlint-gradle` to `14.2.0`.
- Minimum Flutter SDK requirement of `3.44.0`.
- Bundled R8/ProGuard consumer rules (`WorkManager` / `RoomDatabase`) for Android release builds.
- Preserved partial files and resume support across app-specific storage and `MediaStore` public Downloads on Android 10+.
- Improved background isolate callback initialization and concurrent task delivery.

The original plugin classes, download mechanisms, database structure,
notification resources, and native platform identifiers are retained.

Android build compatibility has been tested in the development environment.
Bundled `consumerProguardFiles` rules protect WorkManager's `WorkDatabase`
under R8 full mode in release builds without manual ProGuard edits.
The AGP 8 compatibility configuration and iOS integration require additional
testing for this release.

## Features

- Background file downloads.
- Download progress tracking.
- Pause and resume downloads.
- Retry failed downloads.
- Cancel individual or all download tasks.
- Persistent download task storage using SQLite.
- Download notifications on Android.
- Open downloaded files.
- Custom HTTP request headers.
- Configurable concurrent download tasks.
- Localized download notifications.
- Background isolate callbacks.

## Requirements

| Requirement | Version |
| --- | --- |
| Flutter | 3.44.0 or later |
| Dart | >=3.6.0 <4.0.0 |
| Java | 17 |
| Platforms | Android and iOS |

The effective Dart SDK requirement also depends on the Flutter SDK being used.

## Installation

Add the package to your `pubspec.yaml`:

```yaml
dependencies:
  flutter_downloader_compat: ^1.0.2
```

Or install it using:

```bash
flutter pub add flutter_downloader_compat
```

Then run:

```bash
flutter pub get
```

## Migrating from flutter_downloader

Remove the original dependency:

```yaml
flutter_downloader: ^1.12.1
```

Replace it with:

```yaml
flutter_downloader_compat: ^1.0.2
```

Update your Dart imports:

Before:

```dart
import 'package:flutter_downloader/flutter_downloader.dart';
```

After:

```dart
import 'package:flutter_downloader_compat/flutter_downloader_compat.dart';
```

The `FlutterDownloader` class and its existing public methods remain unchanged.

For iOS projects using Swift, also update the native module import:

```swift
import flutter_downloader_compat
```

Do not install both packages in the same application, as they share native
plugin identifiers and communication channels.

## Security

This fork is based on `flutter_downloader` version `1.12.1`, which includes
security updates from the original project.

Older versions of the original package had known SQL injection vulnerabilities.
The upstream security fixes are retained in this fork.

Security recommendations:

- Prefer HTTPS download URLs.
- Keep SSL certificate verification enabled.
- Do not use untrusted input to construct raw SQL queries.
- Avoid exposing sensitive HTTP headers or authentication tokens in logs.
- Request only the permissions required by your application.

This package has not undergone an independent security audit.

## Android storage and background considerations

Android 10 and 11 introduced scoped storage restrictions for shared external
directories.

- Setting `saveInPublicStorage: true` on Android 10+ writes downloads into the
  public Downloads collection via `MediaStore` instead of raw filesystem paths.
- Repeated downloads with the same filename automatically generate unique names
  (such as `file (1).jpg`) without overwriting existing files.
- Partial downloads can be resumed in both app-specific storage and
  `MediaStore` public Downloads when the server supports HTTP `Range` requests
  (`206 Partial Content`).
- If Android or `WorkManager` stops an active download in the background (for
  example when removing the app from Recents), explicit user `cancel`/`cancelAll`
  is distinguished from system interruption so partial data and progress are
  preserved and can be resumed via `FlutterDownloader.resume()` when reopening
  the app. Note that system **Force Stop** or strict OEM battery restrictions
  still prevent background execution by Android design.

For historical discussions about original storage changes, see the
[upstream pull request](https://github.com/fluttercommunity/flutter_downloader/pull/550).

## iOS integration

### Required configuration

Open your application's iOS project in Xcode.

#### 1. Enable background mode

<img width="512"
src="https://github.com/hnvn/flutter_downloader/blob/master/screenshot/enable_background_mode.png?raw=true"/>

#### 2. Add the SQLite library

<p>
  <img width="512"
  src="https://github.com/hnvn/flutter_downloader/blob/master/screenshot/add_sqlite_1.png?raw=true"/>
</p>

<p>
  <img width="512"
  src="https://github.com/hnvn/flutter_downloader/blob/master/screenshot/add_sqlite_2.png?raw=true"/>
</p>

#### 3. Configure AppDelegate

Objective-C:

```objective-c
// AppDelegate.h

#import <Flutter/Flutter.h>
#import <UIKit/UIKit.h>

@interface AppDelegate : FlutterAppDelegate

@end
```

```objective-c
// AppDelegate.m

#include "AppDelegate.h"
#include "GeneratedPluginRegistrant.h"
#import <flutter_downloader_compat/FlutterDownloaderPlugin.h>

@implementation AppDelegate

void registerPlugins(NSObject<FlutterPluginRegistry>* registry) {
    if (![registry hasPlugin:@"FlutterDownloaderPlugin"]) {
        [FlutterDownloaderPlugin registerWithRegistrar:
            [registry registrarForPlugin:@"FlutterDownloaderPlugin"]];
    }
}

- (BOOL)application:(UIApplication *)application
    didFinishLaunchingWithOptions:(NSDictionary *)launchOptions {

    [GeneratedPluginRegistrant registerWithRegistry:self];

    [FlutterDownloaderPlugin
        setPluginRegistrantCallback:registerPlugins];

    return [super application:application
        didFinishLaunchingWithOptions:launchOptions];
}

@end
```

Or Swift:

```swift
import UIKit
import Flutter
import flutter_downloader_compat

@UIApplicationMain
@objc class AppDelegate: FlutterAppDelegate {
    override func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions:
            [UIApplication.LaunchOptionsKey: Any]?
    ) -> Bool {
        GeneratedPluginRegistrant.register(with: self)

        FlutterDownloaderPlugin.setPluginRegistrantCallback(registerPlugins)

        return super.application(
            application,
            didFinishLaunchingWithOptions: launchOptions
        )
    }
}

private func registerPlugins(registry: FlutterPluginRegistry) {
    if !registry.hasPlugin("FlutterDownloaderPlugin") {
        FlutterDownloaderPlugin.register(
            with: registry.registrar(
                forPlugin: "FlutterDownloaderPlugin"
            )!
        )
    }
}
```

### Optional configuration

#### HTTP requests

HTTPS is strongly recommended.

If your application must download files from an HTTP server, configure an
App Transport Security (ATS) exception for that specific domain in
`Info.plist`:

```xml
<key>NSAppTransportSecurity</key>
<dict>
    <key>NSExceptionDomains</key>
    <dict>
        <key>example.com</key>
        <dict>
            <key>NSIncludesSubdomains</key>
            <true/>
            <key>NSExceptionAllowsInsecureHTTPLoads</key>
            <true/>
        </dict>
    </dict>
</dict>
```

Replace `example.com` with your server's domain.

Avoid disabling ATS globally or reducing the minimum TLS version.
ATS exceptions may require justification during App Store review.

#### Configure maximum concurrent download tasks

The plugin allows three concurrent download tasks by default.

To change this limit, add the following configuration to `Info.plist`:

```xml
<key>FDMaximumConcurrentTasks</key>
<integer>5</integer>
```

#### Localize notification messages

To customize the notification displayed when all download tasks have
completed, add and localize the following value in `Info.plist`:

```xml
<key>FDAllFilesDownloadedMessage</key>
<string>All files have been downloaded</string>
```

See [Info.plist localization][ios_localization] for more information.

### Storage

For the standard integration, use an appropriate directory within the
application sandbox, such as `NSDocumentDirectory`.

## Android integration

No additional native configuration is required for basic download
functionality.

Depending on your application, the following optional settings may be needed.

### Open downloaded files from notifications

To open a downloaded file when the user taps a download notification, add
the following provider inside the `<application>` element of your
`AndroidManifest.xml`:

```xml
<provider
    android:name="vn.hunghd.flutterdownloader.DownloadedFileProvider"
    android:authorities="${applicationId}.flutter_downloader.provider"
    android:exported="false"
    android:grantUriPermissions="true">

    <meta-data
        android:name="android.support.FILE_PROVIDER_PATHS"
        android:resource="@xml/provider_paths"/>

</provider>
```

The original provider authority is intentionally retained for compatibility.

Notes:

- Files must be stored in a location accessible through the configured
  provider.
- Your device must have an application capable of opening the downloaded
  file type.
- Android storage restrictions may vary depending on the Android version.

### Configure maximum concurrent download tasks

The plugin uses WorkManager to manage background download tasks.

To configure a fixed concurrency limit, add the following to your
`AndroidManifest.xml`:

```xml
<!-- Disable the default WorkManager initializer -->

<provider
    android:name="androidx.startup.InitializationProvider"
    android:authorities="${applicationId}.androidx-startup"
    android:exported="false"
    tools:node="merge">

    <meta-data
        android:name="androidx.work.WorkManagerInitializer"
        android:value="androidx.startup"
        tools:node="remove"/>

</provider>

<!-- Configure the custom downloader initializer -->

<provider
    android:name="vn.hunghd.flutterdownloader.FlutterDownloaderInitializer"
    android:authorities="${applicationId}.flutter-downloader-init"
    android:exported="false">

    <meta-data
        android:name="vn.hunghd.flutterdownloader.MAX_CONCURRENT_TASKS"
        android:value="5"/>

</provider>
```

Make sure the manifest declares the `tools` namespace:

```xml
xmlns:tools="http://schemas.android.com/tools"
```

### Localize download notifications

To customize notification messages, add the following strings to your
application's Android string resources:

```xml
<string name="flutter_downloader_notification_started">Download started</string>
<string name="flutter_downloader_notification_in_progress">Download in progress</string>
<string name="flutter_downloader_notification_canceled">Download canceled</string>
<string name="flutter_downloader_notification_failed">Download failed</string>
<string name="flutter_downloader_notification_complete">Download complete</string>
<string name="flutter_downloader_notification_paused">Download paused</string>
```

These resource names are retained from the original package.

Learn more about
[Android application localization][android_localization].

### Install APK files

If your application requires opening downloaded APK files for installation,
you may need the following permission:

```xml
<uses-permission
    android:name="android.permission.REQUEST_INSTALL_PACKAGES"/>
```

Only request this permission if it is necessary for your application's
functionality and permitted by applicable distribution policies.

### Cleartext HTTP traffic

Android may restrict cleartext HTTP connections.

Prefer HTTPS instead of enabling unrestricted cleartext traffic.

See also:

- [Android network security configuration][android_network_security]

## Usage

### Import and initialize

Initialize the plugin before using any download methods:

```dart
import 'package:flutter/material.dart';
import 'package:flutter_downloader_compat/flutter_downloader_compat.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();

  await FlutterDownloader.initialize(
    debug: false,
    ignoreSsl: false,
  );

  runApp(const MaterialApp(
    home: Scaffold(),
  ));
}
```

Parameters:

- `debug`: Enables or disables debug logging.
- `ignoreSsl`: Controls whether SSL certificate validation is bypassed
  where supported. Keep this option set to `false` in production.

### Create a new download task

The destination directory must exist before creating the download task.

```dart
final taskId = await FlutterDownloader.enqueue(
  url: 'https://example.com/file.pdf',
  headers: {},
  savedDir: directoryPath,
  showNotification: true,
  openFileFromNotification: true,
);
```

Parameters:

- `url`: The download URL.
- `headers`: Optional HTTP request headers.
- `savedDir`: The existing destination directory.
- `showNotification`: Show download progress notifications on Android.
- `openFileFromNotification`: Open the downloaded file when its notification
  is tapped on Android.

### Track download progress

Register a callback to receive download progress and status updates:

```dart
await FlutterDownloader.registerCallback(downloadCallback);
```

The callback must be a top-level or static function. A top-level function
annotated with `@pragma('vm:entry-point')` is recommended.

Download callbacks execute in a background isolate, while the application UI
runs in the main isolate.

Use `ReceivePort` and `IsolateNameServer` to communicate between the isolates:

```dart
import 'dart:isolate';
import 'dart:ui';

import 'package:flutter/material.dart';
import 'package:flutter_downloader_compat/flutter_downloader_compat.dart';

@pragma('vm:entry-point')
void downloadCallback(
  String id,
  int status,
  int progress,
) {
  final SendPort? send =
      IsolateNameServer.lookupPortByName(
    'downloader_send_port',
  );

  send?.send([id, status, progress]);
}

class MyDownloadWidget extends StatefulWidget {
  const MyDownloadWidget({super.key});

  @override
  State<MyDownloadWidget> createState() => _MyDownloadWidgetState();
}

class _MyDownloadWidgetState extends State<MyDownloadWidget> {
  final ReceivePort _port = ReceivePort();

  @override
  void initState() {
    super.initState();

    IsolateNameServer.registerPortWithName(
      _port.sendPort,
      'downloader_send_port',
    );

    _port.listen((dynamic data) {
      final String id = data[0] as String;
      final DownloadTaskStatus status =
          DownloadTaskStatus.fromInt(data[1] as int);
      final int progress = data[2] as int;

      if (!mounted) return;

      setState(() {
        // Update the corresponding download task.
      });
    });

    FlutterDownloader.registerCallback(downloadCallback);
  }

  @override
  void dispose() {
    IsolateNameServer.removePortNameMapping(
      'downloader_send_port',
    );

    _port.close();

    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return const SizedBox.shrink();
  }
}
```

The `@pragma('vm:entry-point')` annotation is required to prevent the
callback from being removed by tree shaking in release builds.

> [!IMPORTANT]
> On Flutter 3.29+ (Dart 3.7+), if you place `downloadCallback` as a `static`
> method inside a class (instead of a top-level function), you must annotate
> **both** the enclosing class and the `static` method with
> `@pragma('vm:entry-point')`.
>
> Also note that `IsolateNameServer` port updates are only delivered while the
> UI isolate is alive. On Android devices with aggressive background/battery
> restrictions, call `FlutterDownloader.loadTasks()` on app startup and when
> returning to the foreground (`AppLifecycleState.resumed`) to sync task states.

### Load all download tasks

```dart
final List<DownloadTask>? tasks =
    await FlutterDownloader.loadTasks();
```

### Load tasks using a raw SQL query

```dart
final List<DownloadTask>? tasks =
    await FlutterDownloader.loadTasksWithRawQuery(
  query: 'SELECT * FROM task WHERE status = 3',
);
```

Use `SELECT *` to ensure all required database fields are available when
creating `DownloadTask` objects.

Only use trusted queries. Never concatenate untrusted user input into SQL
statements.

### Download task database

Download task information is stored in an internal SQLite table named `task`.

The table includes information such as:

- Task identifier.
- Download URL.
- Download status.
- Download progress.
- File name.
- Destination directory.
- Request headers.
- Resumable state.
- Notification settings.
- Task creation time.

The original database structure is retained. Applications should use the
provided public methods instead of directly modifying the internal database.

### Cancel a task

```dart
await FlutterDownloader.cancel(
  taskId: taskId,
);
```

### Cancel all tasks

```dart
await FlutterDownloader.cancelAll();
```

### Pause a task

```dart
await FlutterDownloader.pause(
  taskId: taskId,
);
```

### Resume a task

```dart
final newTaskId = await FlutterDownloader.resume(
  taskId: taskId,
);
```

Resuming a download creates a new background task and may return a new
task identifier.

Update your application's task tracking to use the new identifier.

### Retry a failed or canceled task

```dart
final newTaskId = await FlutterDownloader.retry(
  taskId: taskId,
);
```

Retrying a failed or canceled download may return a new task identifier.

### Remove a task

```dart
await FlutterDownloader.remove(
  taskId: taskId,
  shouldDeleteContent: false,
);
```

Set `shouldDeleteContent` to `true` if the downloaded file should also
be deleted.

### Open a downloaded file

```dart
await FlutterDownloader.open(
  taskId: taskId,
);
```

Opening a file requires a supported file location and an installed
application capable of handling its file type.

## Example

See the [example](example/) directory for a demonstration of the plugin's
download management features.

## Issues and contributions

Bug reports, compatibility improvements, and pull requests are welcome.

- [GitHub repository](https://github.com/EngMohamedsadeq/flutter_downloader)
- [Report an issue](https://github.com/EngMohamedsadeq/flutter_downloader/issues)
- [Changelog](CHANGELOG.md)

When reporting an issue, please include:

- Flutter and Dart versions.
- Android or iOS version.
- AGP and Gradle versions for Android build issues.
- Relevant error messages.
- Steps to reproduce the problem.

## Credits

This package is based on the original
[flutter_downloader](https://github.com/fluttercommunity/flutter_downloader)
plugin, originally developed by
[hnvn](https://github.com/hnvn) and maintained by the Flutter Community
and its contributors.

All original contributions and copyright notices remain credited to their
respective authors.

This independent fork is maintained by
[EngMohamedsadeq](https://github.com/EngMohamedsadeq), with a focus on
compatibility with modern Flutter and Android build environments.

This project is not an official Flutter Community package and is not
endorsed by the original maintainers.

## License

Distributed under the original BSD 3-Clause license.

See the [LICENSE](LICENSE) file for details.

[work_manager]: https://developer.android.com/topic/libraries/architecture/workmanager
[url_session_download_task]: https://developer.apple.com/documentation/foundation/nsurlsessiondownloadtask
[android_localization]: https://developer.android.com/training/basics/supporting-devices/languages
[android_network_security]: https://developer.android.com/privacy-and-security/security-config
[ios_localization]: https://developer.apple.com/library/archive/documentation/General/Reference/InfoPlistKeyReference/Articles/AboutInformationPropertyListFiles.html
