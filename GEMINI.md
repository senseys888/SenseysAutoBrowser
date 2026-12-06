# Sensey's Auto Browser — Proje Kuralları

1. **Otomatik Sürüm Güncelleme (Zorunlu)**:
   - Kodda yapılan **her özellik eklemesi, hata düzeltmesi veya güncellemede**, kullanıcı ayrıca söylemese bile otomatik olarak:
     - `app/build.gradle.kts` içindeki `versionCode` (+1) ve `versionName` değerlerini artır.
     - `app/src/main/java/com/app45/senseysbrowser/BrowserController.kt` içindeki `buildHomeDashboardHtml()` ana ekran sürüm bilgisini (`home-version-footer` ve varsayılan sürüm değerlerini) aynı sürümle eşzamanlı güncelle.

2. **Derleme (Build) Kuralı (Zorunlu)**:
   - Kullanıcı açıkça **"build yap"** veya **"build al"** demeden Gradle derlemesi (`gradlew assembleDebug` / `assembleRelease` vb.) çalıştırma.
