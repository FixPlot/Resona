-keepclassmembers enum com.aidj.app.** { *; }
-keep class com.aidj.app.Track { *; }
-keep class com.aidj.app.DjUiState { *; }
-keep class com.aidj.app.SleepTimerState { *; }
-keep class com.aidj.app.ReleaseUpdateInfo { *; }
-keep class com.aidj.app.UpdateUiState { *; }
-keep class com.aidj.app.BackupPreview { *; }
-keep class com.aidj.app.BackupRestoreOptions { *; }
-keep class com.aidj.app.ThemeConfig { *; }
-dontwarn androidx.media3.**

-keep class com.aidj.app.AiDjConfig { *; }
-keep class com.aidj.app.AiDjUiState { *; }
-keep class com.aidj.app.AiMixDirective { *; }

-keep class com.aidj.app.AudioFolder { *; }

-keep class com.aidj.app.Strings { *; }

-keep class com.aidj.app.PendingScrobble { *; }

-keep class com.aidj.app.AnalyzerUiState { *; }

-keep class com.aidj.app.EqConfig { *; }

-keep class com.aidj.app.EqBand { *; }
-keep class com.aidj.app.CustomEqPreset { *; }

# FFmpeg Media3 decoder & NativeAudioEngine JNI
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class com.aidj.app.NativeAudioEngine { *; }
-keep class com.aidj.app.OutputDeviceItem { *; }
-keep class com.aidj.app.AudioOutputUiState { *; }
-keep class com.aidj.app.ListenEvent { *; }
-keep class com.aidj.app.LibraryAiConfig { *; }
-keep class com.aidj.app.LyricsTranslateConfig { *; }
-keep class com.aidj.app.VisualizerConfig { *; }
-keep class com.aidj.app.VisualizerPreset { *; }

# NewPipeExtractor & Rhino JS engine
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class com.grack.nanojson.** { *; }
-dontwarn org.schabi.newpipe.**
-dontwarn org.mozilla.**
-dontwarn org.jsoup.**
-dontwarn com.grack.nanojson.**
-dontwarn javax.xml.**
-dontwarn java.beans.**
-dontwarn java.awt.**
-dontwarn sun.misc.**

-keep class com.aidj.app.TrackMood { *; }
-keep class com.aidj.app.MoodScanState { *; }
