/// Provides the capability of creating and managing background download tasks.
///
/// This plugin uses WorkManager on Android and NSURLSessionDownloadTask
/// on iOS to manage background downloads.
///
/// Download task information is persisted in an SQLite database.
///
/// This package is an independent fork of flutter_downloader, updated
/// for compatibility with AGP 9, Gradle 9, Built-in Kotlin, and Java 17.
///
/// Original author: hunghd (hunghd.yb@gmail.com).
/// Fork maintainer: EngMohamedsadeq.
library;

export 'src/downloader.dart';
export 'src/exceptions.dart';
export 'src/models.dart';
