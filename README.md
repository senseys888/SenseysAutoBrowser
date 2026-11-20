# Sensey's Auto Browser

Sensey's Auto Browser, Android Auto ve Android Automotive OS (ör. Renault OpenR Link) sistemleri ile telefonlar için geliştirilmiş açık kaynaklı bir araç içi web tarayıcısı ve multimedya oynatıcı uygulamasıdır.

---

## 🚀 Temel Özellikler

- **Araç Ekranı Optimizasyonu:** Dokunmatik araç ekranları ve farklı en-boy oranlarına (yatay/dikey) uyumlu arayüz.
- **Web Tarayıcısı:** Masaüstü/mobil mod geçişi, sekmeler ve yer imleri desteği.
- **Multimedya ve Radyo:** Çevrimiçi radyo istasyonları, ses ekolayzırı ve oynatma denetimleri.
- **Ekran Yansıtma (Screen Mirroring):** `MediaProjection` altyapısı ile telefon ekranını araç konsoluna yansıtma.
- **Arka Plan ve Yaşam Döngüsü:** Araç hareket halindeyken veya ekran durumu değiştiğinde kesintisiz medya desteği.
- **Shizuku Entegrasyonu:** Gelişmiş araç kısıtlamalarını yönetmek ve sistem servislerine güvenli erişim için isteğe bağlı Shizuku desteği.

---

## 🛠️ Gereksinimler ve Derleme

- **Minimum SDK:** Android 7.0 (API 24)
- **Hedef SDK:** Android 13 (API 33) / Derleme SDK: Android 15
- **Geliştirme Ortamı:** Android Studio Ladybug veya üzeri
- **JDK:** Java 11+

### Kaynak Koddan Derleme

```bash
git clone https://github.com/KULLANICI_ADINIZ/SenseysAutoBrowser.git
cd SenseysAutoBrowser
./gradlew assembleRelease
```

Oluşan APK dosyası `app/build/outputs/apk/release/` dizininde yer alacaktır.

---

## ⚠️ Sorumluluk Reddi (Disclaimer)

1. **Sürüş Güvenliği:** Bu uygulama yalnızca araç park halindeyken, test/geliştirme ortamlarında veya yolcu ekranlarında kullanılmak üzere tasarlanmıştır. Sürüş esnasında video izlemek veya ekrana odaklanmak dikkat dağınıklığına ve kazalara yol açabilir. Trafik güvenliği ve kurallara uyum tamamen sürücünün sorumluluğundadır.
2. **Yayın ve İçerikler:** Bu uygulama içinde herhangi bir telifli yayın, kanal veya hazır liste barındırmaz. Uygulama yalnızca bir oynatıcı ve tarayıcı araçtır; yüklenen veya ziyaret edilen tüm içeriklerin yasal sorumluluğu kullanıcıya aittir.

---

## 📄 Lisans

Bu proje [MIT Lisansı](LICENSE) altında sunulmaktadır.
