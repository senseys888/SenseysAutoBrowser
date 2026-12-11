# Sensey's Auto Browser

Sensey's Auto Browser; Android tabanlı araç multimedya sistemleri (2 GB+ RAM üniteler dahil), Android Automotive OS (ör. Renault OpenR Link), Android Auto ve telefonlar için geliştirilmiş hızlı, hafif ve açık kaynaklı bir araç içi web tarayıcısı ve multimedya merkezidir.

---

## 🚀 Temel Özellikler

- **Özelleştirilebilir 2 Satırlı Araç Ana Ekranı:** **6 (`3×2`)**, **8 (`4×2`)** veya **10 (`5×2`)** ana buton seçeneği, otomatik ölçeklenen kart boyutları ve hızlı favori kısayol şeridi.
- **2 GB / Düşük RAM Optimizasyonu & Tek Dokunuşla Bellek Rahatlatma:** Üst çubukta ve hızlı menüde canlı RAM doluluk göstergesi (`⚡ %XX`), tek dokunuşla önbellek/arka plan bellek temizleme, otomatik `onTrimMemory` koruması ve `WebView` çökme kurtarma mekanizması.
- **Araç İçi Web & YouTube Deneyimi:** Reklam atlama (`AdSkipper`), ekran oranları (`Standart`, `Ekrana Sığdır`, `Tam Doldur`, `Yakınlaştır`), dahili araç klavyesi ve mobil/tam ekran uyumlu tarayıcı.
- **Yerel Müzik Çalar & Gerçek Zamanlı Spektrum:** Cihazdaki müzik ve özel klasörleri (SAF) tarama, gömülü ID3 albüm kapağı desteği ve donanım ses çıkış gecikmesine senkronize halka spektrum görselleştiricisi.
- **Canlı TV & IPTV Oynatıcı:** Ulusal kanallar, M3U ve Xtream Codes desteği ile yerleşik yerel akış proxy altyapısı.
- **Kesintisiz Online Radyo Motoru:** Native `ExoPlayer` + `MediaPlayback` ön plan servisi ile arka planda ve navigasyon yan ekranında kesintisiz radyo yayını.
- **Sesli Asistan & Akıllı Karşılama:** Türkçe sesli komutlarla kanal/radyo/video açma, arabaya binişte sesli karşılama ve canlı konum/şehir tabanlı hava durumu & gün özeti.
- **Arka Plan & Sürüş Yaşam Döngüsü:** Araç hareket halindeyken veya ekran odağı değiştiğinde kesintisiz medya oynatma ve isteğe bağlı **Shizuku** entegrasyonu.

---

## 🛠️ Gereksinimler ve Derleme

- **Minimum SDK:** Android 7.0 (API 24)
- **Hedef SDK:** Android 13 (API 33)
- **Geliştirme Ortamı:** Android Studio Ladybug veya üzeri
- **JDK:** Java 11+

### Kaynak Koddan Derleme

```bash
git clone https://github.com/senseys888/SenseysAutoBrowser.git
cd SenseysAutoBrowser
./gradlew assembleRelease
```

Oluşan APK dosyası `app/build/outputs/apk/release/` dizininde yer alacaktır.

---

## ⚠️ Sorumluluk Reddi (Disclaimer)

1. **Sürüş Güvenliği:** Bu uygulama yalnızca araç park halindeyken, test/geliştirme ortamlarında veya yolcu ekranlarında kullanılmak üzere tasarlanmıştır. Sürüş esnasında video izlemek veya ekrana odaklanmak dikkat dağınıklığına ve kazalara yol açabilir. Trafik güvenliği ve kurallara uyum tamamen sürücünün sorumluluğundadır.
2. **Yayın ve İçerikler:** Bu uygulama içinde herhangi bir telifli yayın, kanal veya hazır ücretli liste barındırmaz. Uygulama yalnızca bir oynatıcı ve tarayıcı araçtır; yüklenen veya ziyaret edilen tüm içeriklerin yasal sorumluluğu kullanıcıya aittir.

---

## 📄 Lisans

Bu proje [MIT Lisansı](LICENSE) altında sunulmaktadır.
