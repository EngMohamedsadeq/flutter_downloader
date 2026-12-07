class DownloadItems {
  static const documents = [
    DownloadItem(
      name: 'Download PDF (8 MB) - تنزيل مستند',
      url:
          'http://enos.itcollege.ee/~jpoial/allalaadimised/reading/Android-Programming-Cookbook.pdf',
    ),
    DownloadItem(
      name: 'Download PDF (2 MB) - تنزيل مستند',
      url: 'https://download.blender.org/ED/poster.pdf',
    ),
  ];

  static const images = [
    DownloadItem(
      name: 'Download Image 1 - تنزيل صورة 1',
      url:
          'https://upload.wikimedia.org/wikipedia/commons/6/60/The_Organ_at_Arches_National_Park_Utah_Corrected.jpg',
    ),
    DownloadItem(
      name: 'Download Image 2 - تنزيل صورة 2',
      url:
          'https://upload.wikimedia.org/wikipedia/commons/7/78/Canyonlands_National_Park%E2%80%A6Needles_area_%286294480744%29.jpg',
    ),
    DownloadItem(
      name: 'Download Image 3 - تنزيل صورة 3',
      url:
          'https://upload.wikimedia.org/wikipedia/commons/b/b2/Sand_Dunes_in_Death_Valley_National_Park.jpg',
    ),
    DownloadItem(
      name: 'Download Image 4 - تنزيل صورة 4',
      url:
          'https://upload.wikimedia.org/wikipedia/commons/e/e4/GatesofArctic.jpg',
    ),
  ];

  static const videos = [
    DownloadItem(
      name: 'Download MP4 (65 MB) - تنزيل فيديو',
      url:
          'https://storage.googleapis.com/exoplayer-test-media-0/BigBuckBunny_320x180.mp4',
    ),
    DownloadItem(
      name: 'Download MOV (104 MB) - تنزيل فيديو',
      url: 'https://download.blender.org/ED/elephantsdream-480-h264-st-aac.mov',
    ),
  ];

  static const apks = [
    DownloadItem(
      name: 'Download APK (7 MB) - تنزيل تطبيق',
      url:
          'https://github.com/bartekpacia/spitfire/releases/download/v1.2.0/spitfire.apk',
    ),
  ];
}

class DownloadItem {
  const DownloadItem({required this.name, required this.url});

  final String name;
  final String url;
}
