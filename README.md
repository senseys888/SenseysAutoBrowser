<div align="center">
  <img src="logo.png" alt="Sensey's Auto Browser Logo" width="128" />
  <h1>Sensey's Auto Browser</h1>
  <p>
    <b>Android araç multimedya sistemleri (2 GB+ RAM üniteler dahil), Android Automotive OS (ör. Renault OpenR Link), Android Auto ve telefonlar için geliştirilmiş hızlı, hafif ve açık kaynaklı araç içi web tarayıcısı ve multimedya merkezi.</b>
  </p>
  <p>
    <a href="https://github.com/senseys888/SenseysAutoBrowser/releases"><b>⬇️ Son Sürüm APK İndir (Releases)</b></a>
  </p>
</div>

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

## 📦 APK İndirme ve Kurulum Rehberi

Güncel APK dosyasını [**Releases**](https://github.com/senseys888/SenseysAutoBrowser/releases) sayfasından indirdikten sonra kullanım şeklinize göre aşağıdaki adımları izleyin:

### 1. Android Araç Multimedya Ekranları / AAOS (Doğrudan Kurulum)
- Aracınızın kendi Android multimedya sistemine (tablet ekran / Android Automotive OS) veya telefonda doğrudan kullanım için `senseysauto.apk` dosyasını indirip standart bir uygulama gibi yüklemeniz yeterlidir.
- **KingInstaller veya Shizuku gerekmez;** kurulum tamamlandığında doğrudan açılır.

### 2. Telefon Üzerinden Android Auto Bağlantısı
Google, Play Store dışından normal şekilde kurulan üçüncü parti video/tarayıcı APK'larını Android Auto menüsünde gizler. Uygulamanın araç ekranındaki Android Auto listesinde görünmesi için:

1. **Android Auto Geliştirici Modunu Açın:**
   - Telefonunuzda **Ayarlar ➔ Bağlı Cihazlar ➔ Android Auto** ekranına girin.
   - En alttaki **Sürüm** satırına **10 kez** art arda dokunarak *Geliştirici Modu*'nu etkinleştirin.
   - Sağ üstteki `⋮` menüsünden **Geliştirici Ayarları**'na girip **Bilinmeyen Kaynaklar (Unknown Sources)** seçeneğini işaretleyin.
2. **Uygulamayı Android Auto Uyumlu Kurun (İki Yöntemden Biri):**
   - **Yöntem A — KingInstaller ile Kurulum:** İndirdiğiniz APK dosyasını telefonunuzda **KingInstaller** uygulaması üzerinden kurun.
   - **Yöntem B — Shizuku ile Tek Tıkla Tanımlama:** APK'yı normal şekilde kurup açın, uygulama içindeki **⚙️ Ayarlar & Android Auto** menüsünden **Shizuku** izni vererek kurulum kaynağını ve sürüş izinlerini tek tuşla aktif edin.

---

## 🛠️ Geliştiriciler İçin Gereksinimler ve Derleme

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
