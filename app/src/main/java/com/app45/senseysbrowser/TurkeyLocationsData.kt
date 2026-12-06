package com.app45.senseysbrowser

import org.json.JSONArray
import org.json.JSONObject

/**
 * Türkiye'nin 81 ili ve tüm resmi ilçeleri.
 * Hem WebView içindeki hızlı İl -> İlçe seçici ve anlık çevrimdışı filtreleme için,
 * hem de SmartWeatherHelper içinde "Manisa Alaşehir" / "Alaşehir, Manisa" gibi birleşik
 * aramaları doğru ayrıştırmak için kullanılır.
 */
object TurkeyLocationsData {

    data class ProvinceEntry(
        val plate: String,
        val name: String,
        val districts: List<String>
    )

    val PROVINCES: List<ProvinceEntry> by lazy {
        RAW_DATA.map { (plate, name, csv) ->
            ProvinceEntry(
                plate = plate,
                name = name,
                districts = csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            )
        }
    }

    private val provinceByNormName: Map<String, ProvinceEntry> by lazy {
        PROVINCES.associateBy { normalizeSearchKey(it.name) }
    }

    fun findProvince(text: String): ProvinceEntry? {
        val key = normalizeSearchKey(text)
        if (key.isEmpty()) return null
        return provinceByNormName[key]
    }

    /**
     * Türkçe karakterleri ve büyük/küçük harf farklarını ortadan kaldırarak
     * karşılaştırma/arama anahtarı üretir (Örn: "Alaşehir" -> "alasehir", "İzmir" -> "izmir").
     */
    fun normalizeSearchKey(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input.trim()) {
            val mapped = when (ch) {
                'İ', 'I', 'ı', 'i' -> 'i'
                'Ş', 'ş' -> 's'
                'Ğ', 'ğ' -> 'g'
                'Ü', 'ü' -> 'u'
                'Ö', 'ö' -> 'o'
                'Ç', 'ç' -> 'c'
                'Â', 'â' -> 'a'
                'Î', 'î' -> 'i'
                'Û', 'û' -> 'u'
                else -> ch.lowercaseChar()
            }
            if (mapped.isLetterOrDigit() || mapped == ' ') {
                sb.append(mapped)
            } else {
                sb.append(' ')
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    /**
     * Open-Meteo gibi bazı arama indekslerinde Türkçe karakterli sorgu eşleşmezse
     * yedek olarak kullanılacak ASCII karşılığını üretir (Örn: "Alaşehir" -> "Alasehir").
     */
    fun toAsciiQuery(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input.trim()) {
            sb.append(
                when (ch) {
                    'İ' -> 'I'
                    'ı' -> 'i'
                    'Ş' -> 'S'
                    'ş' -> 's'
                    'Ğ' -> 'G'
                    'ğ' -> 'g'
                    'Ü' -> 'U'
                    'ü' -> 'u'
                    'Ö' -> 'O'
                    'ö' -> 'o'
                    'Ç' -> 'C'
                    'ç' -> 'c'
                    'Â' -> 'A'
                    'â' -> 'a'
                    else -> ch
                }
            )
        }
        return sb.toString()
    }

    private var cachedJsonArrayString: String? = null

    fun toJsonArrayString(): String {
        cachedJsonArrayString?.let { return it }
        val arr = JSONArray()
        for (prov in PROVINCES) {
            val dArr = JSONArray()
            for (d in prov.districts) {
                dArr.put(d)
            }
            val obj = JSONObject().apply {
                put("p", prov.plate)
                put("n", prov.name)
                put("d", dArr)
            }
            arr.put(obj)
        }
        val built = arr.toString()
        cachedJsonArrayString = built
        return built
    }

    data class DistrictMatch(
        val district: String,
        val province: ProvinceEntry
    )

    fun findUniqueOrMatchingDistrict(
        districtText: String,
        provinceHint: String? = null
    ): DistrictMatch? {
        val dKey = normalizeSearchKey(districtText)
        if (dKey.isEmpty()) return null
        val pHintKey = provinceHint?.let { normalizeSearchKey(it) }?.takeIf { it.isNotEmpty() }

        val matches = mutableListOf<DistrictMatch>()
        for (prov in PROVINCES) {
            if (pHintKey != null && normalizeSearchKey(prov.name) != pHintKey) continue
            for (dist in prov.districts) {
                if (normalizeSearchKey(dist) == dKey) {
                    matches.add(DistrictMatch(dist, prov))
                }
            }
        }
        return if (matches.size == 1) matches[0] else null
    }

    private val RAW_DATA: List<Triple<String, String, String>> = listOf(
        Triple("01", "Adana", "Aladağ,Ceyhan,Çukurova,Feke,İmamoğlu,Karaisalı,Karataş,Kozan,Pozantı,Saimbeyli,Sarıçam,Seyhan,Tufanbeyli, Yumurtalık,Yüreğir"),
        Triple("02", "Adıyaman", "Besni,Çelikhan,Gerger,Gölbaşı,Kahta,Merkez,Samsat,Sincik,Tut"),
        Triple("03", "Afyonkarahisar", "Başmakçı,Bayat,Bolvadin,Çay,Çobanlar,Dazkırı,Dinar,Emirdağ,Evciler,Hocalar,İhsaniye,İscehisar,Kızılören,Merkez,Sandıklı,Sinanpaşa,Sultandağı,Şuhut"),
        Triple("04", "Ağrı", "Diyadin,Doğubayazıt,Eleşkirt,Hamur,Merkez,Patnos,Taşlıçay,Tutak"),
        Triple("05", "Amasya", "Göynücek,Gümüşhacıköy,Hamamözü,Merkez,Merzifon,Suluova,Taşova"),
        Triple("06", "Ankara", "Akyurt,Altındağ,Ayaş,Bala,Beypazarı,Çamlıdere,Çankaya,Çubuk,Elmadağ,Etimesgut,Evren,Gölbaşı,Güdül,Haymana,Kahramankazan,Kalecik,Keçiören,Kızılcahamam,Mamak,Nallıhan,Polatlı,Pursaklar,Sincan,Şereflikoçhisar,Yenimahalle"),
        Triple("07", "Antalya", "Akseki,Aksu,Alanya,Demre,Döşemealtı,Elmalı,Finike,Gazipaşa,Gündoğmuş,İbradı,Kaş,Kemer,Kepez,Konyaaltı,Korkuteli,Kumluca,Manavgat,Muratpaşa,Serik"),
        Triple("08", "Artvin", "Ardanuç,Arhavi,Borçka,Hopa,Kemalpaşa,Merkez,Murgul,Şavşat,Yusufeli"),
        Triple("09", "Aydın", "Bozdoğan,Buharkent,Çine,Didim,Efeler,Germencik,İncirliova,Karacasu,Karpuzlu,Koçarlı,Köşk,Kuşadası,Kuyucak,Nazilli,Söke,Sultanhisar,Yenipazar"),
        Triple("10", "Balıkesir", "Altıeylül,Ayvalık,Balya,Bandırma,Bigadiç,Burhaniye,Dursunbey,Edremit,Erdek,Gömeç,Gönen,Havran,İvrindi,Karesi,Kepsut,Manyas,Marmara,Savaştepe,Sındırgı,Susurluk"),
        Triple("11", "Bilecik", "Bozüyük,Gölpazarı,İnhisar,Merkez,Osmaneli,Pazaryeri,Söğüt,Yenipazar"),
        Triple("12", "Bingöl", "Adaklı,Genç,Karlıova,Kiğı,Merkez,Solhan,Yayladere,Yedisu"),
        Triple("13", "Bitlis", "Adilcevaz,Ahlat,Güroymak,Hizan,Merkez,Mutki,Tatvan"),
        Triple("14", "Bolu", "Dörtdivan,Gerede,Göynük,Kıbrıscık,Mengen,Merkez,Mudurnu,Seben,Yeniçağa"),
        Triple("15", "Burdur", "Ağlasun,Altınyayla,Bucak,Çavdır,Çeltikçi,Gölhisar,Karamanlı,Kemer,Merkez,Tefenni,Yeşilova"),
        Triple("16", "Bursa", "Büyükorhan,Gemlik,Gürsu,Harmancık,İnegöl,İznik,Karacabey,Keles,Kestel,Mudanya,Mustafakemalpaşa,Nilüfer,Orhaneli,Orhangazi,Osmangazi,Yenişehir,Yıldırım"),
        Triple("17", "Çanakkale", "Ayvacık,Bayramiç,Biga,Bozcaada,Çan,Eceabat,Ezine,Gelibolu,Gökçeada,Lapseki,Merkez,Yenice"),
        Triple("18", "Çankırı", "Atkaracalar,Bayramören,Çerkeş,Eldivan,Ilgaz,Kızılırmak,Korgun,Kurşunlu,Merkez,Orta,Şabanözü,Yapraklı"),
        Triple("19", "Çorum", "Alaca,Bayat,Boğazkale,Dodurga,İskilip,Kargı,Laçin,Mecitözü,Merkez,Oğuzlar,Ortaköy,Osmancık,Sungurlu,Uğurludağ"),
        Triple("20", "Denizli", "Acıpayam,Babadağ,Baklan,Bekilli,Beyağaç,Bozkurt,Buldan,Çal,Çameli,Çardak,Çivril,Güney,Honaz,Kale,Merkezefendi,Pamukkale,Sarayköy,Serinhisar,Tavas"),
        Triple("21", "Diyarbakır", "Bağlar,Bismil,Çermik,Çınar,Çüngüş,Dicle,Eğil,Ergani,Hani,Hazro,Kayapınar,Kocaköy,Kulp,Lice,Silvan,Sur,Yenişehir"),
        Triple("22", "Edirne", "Enez,Havsa,İpsala,Keşan,Lalapaşa,Meriç,Merkez,Süloğlu,Uzunköprü"),
        Triple("23", "Elazığ", "Ağın,Alacakaya,Arıcak,Baskil,Karakoçan,Keban,Kovancılar,Maden,Merkez,Palu,Sivrice"),
        Triple("24", "Erzincan", "Çayırlı,İliç,Kemah,Kemaliye,Merkez,Otlukbeli,Refahiye,Tercan,Üzümlü"),
        Triple("25", "Erzurum", "Aşkale,Aziziye,Çat,Hınıs,Horasan,İspir,Karaçoban,Karayazı,Köprüköy,Narman,Oltu,Olur,Palandöken,Pasinler,Pazaryolu,Şenkaya,Tekman,Tortum,Uzundere,Yakutiye"),
        Triple("26", "Eskişehir", "Alpu,Beylikova,Çifteler,Günyüzü,Han,İnönü,Mahmudiye,Mihalgazi,Mihalıççık,Odunpazarı,Sarıcakaya,Seyitgazi,Sivrihisar,Tepebaşı"),
        Triple("27", "Gaziantep", "Araban,İslahiye,Karkamış,Nizip,Nurdağı,Oğuzeli,Şahinbey,Şehitkamil,Yavuzeli"),
        Triple("28", "Giresun", "Alucra,Bulancak,Çamoluk,Çanakçı,Dereli,Doğankent,Espiye,Eynesil,Görele,Güce,Keşap,Merkez,Piraziz,Şebinkarahisar,Tirebolu,Yağlıdere"),
        Triple("29", "Gümüşhane", "Kelkit,Köse,Kürtün,Merkez,Şiran,Torul"),
        Triple("30", "Hakkari", "Çukurca,Derecik,Merkez,Şemdinli,Yüksekova"),
        Triple("31", "Hatay", "Altınözü,Antakya,Arsuz,Belen,Defne,Dörtyol,Erzin,Hassa,İskenderun,Kırıkhan,Kumlu,Payas,Reyhanlı,Samandağ,Yayladağı"),
        Triple("32", "Isparta", "Aksu,Atabey,Eğirdir,Gelendost,Gönen,Keçiborlu,Merkez,Senirkent,Sütçüler,Şarkikaraağaç,Uluborlu,Yalvaç,Yenişarbademli"),
        Triple("33", "Mersin", "Akdeniz,Anamur,Aydıncık,Bozyazı,Çamlıyayla,Erdemli,Gülnar,Mezitli,Mut,Silifke,Tarsus,Toroslar,Yenişehir"),
        Triple("34", "İstanbul", "Adalar,Arnavutköy,Ataşehir,Avcılar,Bağcılar,Bahçelievler,Bakırköy,Başakşehir,Bayrampaşa,Beşiktaş,Beykoz,Beylikdüzü,Beyoğlu,Büyükçekmece,Çatalca,Çekmeköy,Esenler,Esenyurt,Eyüpsultan,Fatih,Gaziosmanpaşa,Güngören,Kadıköy,Kağıthane,Kartal,Küçükçekmece,Maltepe,Pendik,Sancaktepe,Sarıyer,Silivri,Sultanbeyli,Sultangazi,Şile,Şişli,Tuzla,Ümraniye,Üsküdar,Zeytinburnu"),
        Triple("35", "İzmir", "Aliağa,Balçova,Bayındır,Bayraklı,Bergama,Beydağ,Bornova,Buca,Çeşme,Çiğli,Dikili,Foça,Gaziemir,Güzelbahçe,Karabağlar,Karaburun,Karşıyaka,Kemalpaşa,Kınık,Kiraz,Konak,Menderes,Menemen,Narlıdere,Ödemiş,Seferihisar,Selçuk,Tire,Torbalı,Urla"),
        Triple("36", "Kars", "Akyaka,Arpaçay,Digor,Kağızman,Merkez,Sarıkamış,Selim,Susuz"),
        Triple("37", "Kastamonu", "Abana,Ağlı,Araç,Azdavay,Bozkurt,Cide,Çatalzeytin,Daday,Devrekani,Doğanyurt,Hanönü,İhsangazi,İnebolu,Küre,Merkez,Pınarbaşı,Seydiler,Şenpazar,Taşköprü,Tosya"),
        Triple("38", "Kayseri", "Akkışla,Bünyan,Develi,Felahiye,Hacılar,İncesu,Kocasinan,Melikgazi,Özvatan,Pınarbaşı,Sarıoğlan,Sarız,Talas,Tomarza,Yahyalı,Yeşilhisar"),
        Triple("39", "Kırklareli", "Babaeski,Demirköy,Kofçaz,Lüleburgaz,Merkez,Pehlivanköy,Pınarhisar,Vize"),
        Triple("40", "Kırşehir", "Akçakent,Akpınar,Boztepe,Çiçekdağı,Kaman,Merkez,Mucur"),
        Triple("41", "Kocaeli", "Başiskele,Çayırova,Darıca,Derince,Dilovası,Gebze,Gölcük,İzmit,Kandıra,Karamürsel,Kartepe,Körfez"),
        Triple("42", "Konya", "Ahırlı,Akören,Akşehir,Altınekin,Beyşehir,Bozkır,Cihanbeyli,Çeltik,Çumra,Derbent,Derebucak,Doğanhisar,Emirgazi,Ereğli,Güneysınır,Hadim,Halkapınar,Hüyük,Ilgın,Kadınhanı,Karapınar,Karatay,Kulu,Meram,Sarayönü,Selçuklu,Seydişehir,Taşkent,Tuzlukçu,Yalıhüyük,Yunak"),
        Triple("43", "Kütahya", "Altıntaş,Aslanapa,Çavdarhisar,Domaniç,Dumlupınar,Emet,Gediz,Hisarcık,Merkez,Pazarlar,Simav,Şaphane,Tavşanlı"),
        Triple("44", "Malatya", "Akçadağ,Arapgir,Arguvan,Battalgazi,Darende,Doğanşehir,Doğanyol,Hekimhan,Kale,Kuluncak,Pütürge,Yazıhan,Yeşilyurt"),
        Triple("45", "Manisa", "Ahmetli,Akhisar,Alaşehir,Demirci,Gölmarmara,Gördes,Kırkağaç,Köprübaşı,Kula,Salihli,Sarıgöl,Saruhanlı,Selendi,Soma,Şehzadeler,Turgutlu,Yunusemre"),
        Triple("46", "Kahramanmaraş", "Afşin,Andırın,Çağlayancerit,Dulkadiroğlu,Ekinözü,Elbistan,Göksun,Nurhak,Onikişubat,Pazarcık,Türkoğlu"),
        Triple("47", "Mardin", "Artuklu,Dargeçit,Derik,Kızıltepe,Mazıdağı,Midyat,Nusaybin,Ömerli,Savur,Yeşilli"),
        Triple("48", "Muğla", "Bodrum,Dalaman,Datça,Fethiye,Kavaklıdere,Köyceğiz,Marmaris,Menteşe,Milas,Ortaca,Seydikemer,Ula,Yatağan"),
        Triple("49", "Muş", "Bulanık,Hasköy,Korkut,Malazgirt,Merkez,Varto"),
        Triple("50", "Nevşehir", "Acıgöl,Avanos,Derinkuyu,Gülşehir,Hacıbektaş,Kozaklı,Merkez,Ürgüp"),
        Triple("51", "Niğde", "Altunhisar,Bor,Çamardı,Çiftlik,Merkez,Ulukışla"),
        Triple("52", "Ordu", "Akkuş,Altınordu,Aybastı,Çamaş,Çatalpınar,Çaybaşı,Fatsa,Gölköy,Gülyalı,Gürgentepe,İkizce,Kabadüz,Kabataş,Korgan,Kumru,Mesudiye,Perşembe,Ulubey,Ünye"),
        Triple("53", "Rize", "Ardeşen,Çamlıhemşin,Çayeli,Derepazarı,Fındıklı,Güneysu,Hemşin,İkizdere,İyidere,Kalkandere,Merkez,Pazar"),
        Triple("54", "Sakarya", "Adapazarı,Akyazı,Arifiye,Erenler,Ferizli,Geyve,Hendek,Karapürçek,Karasu,Kaynarca,Kocaali,Pamukova,Sapanca,Serdivan,Söğütlü,Taraklı"),
        Triple("55", "Samsun", "19 Mayıs,Alaçam,Asarcık,Atakum,Ayvacık,Bafra,Canik,Çarşamba,Havza,İlkadım,Kavak,Ladik,Salıpazarı,Tekkeköy,Terme,Vezirköprü,Yakakent"),
        Triple("56", "Siirt", "Baykan,Eruh,Kurtalan,Merkez,Pervari,Şirvan,Tillo"),
        Triple("57", "Sinop", "Ayancık,Boyabat,Dikmen,Durağan,Erfelek,Gerze,Merkez,Saraydüzü,Türkeli"),
        Triple("58", "Sivas", "Akıncılar,Altınyayla,Divriği,Doğanşar,Gemerek,Gölova,Gürün,Hafik,İmranlı,Kangal,Koyulhisar,Merkez,Suşehri,Şarkışla,Ulaş,Yıldızeli,Zara"),
        Triple("59", "Tekirdağ", "Çerkezköy,Çorlu,Ergene,Hayrabolu,Kapaklı,Malkara,Marmaraereğlisi,Muratlı,Saray,Süleymanpaşa,Şarköy"),
        Triple("60", "Tokat", "Almus,Artova,Başçiftlik,Erbaa,Merkez,Niksar,Pazar,Reşadiye,Sulusaray,Turhal,Yeşilyurt,Zile"),
        Triple("61", "Trabzon", "Akçaabat,Araklı,Arsin,Beşikdüzü,Çarşıbaşı,Çaykara,Dernekpazarı,Düzköy,Hayrat,Köprübaşı,Maçka,Of,Ortahisar,Sürmene,Şalpazarı,Tonya,Vakfıkebir,Yomra"),
        Triple("62", "Tunceli", "Çemişgezek,Hozat,Mazgirt,Merkez,Nazımiye,Ovacık,Pertek,Pülümür"),
        Triple("63", "Şanlıurfa", "Akçakale,Birecik,Bozova,Ceylanpınar,Eyyübiye,Halfeti,Haliliye,Harran,Hilvan,Karaköprü,Siverek,Suruç,Viranşehir"),
        Triple("64", "Uşak", "Banaz,Eşme,Karahallı,Merkez,Sivaslı,Ulubey"),
        Triple("65", "Van", "Bahçesaray,Başkale,Çaldıran,Çatak,Edremit,Erciş,Gevaş,Gürpınar,İpekyolu,Muradiye,Özalp,Saray,Tuşba"),
        Triple("66", "Yozgat", "Akdağmadeni,Aydıncık,Boğazlıyan,Çandır,Çayıralan,Çekerek,Kadışehri,Merkez,Saraykent,Sarıkaya,Sorgun,Şefaatli,Yenifakılı,Yerköy"),
        Triple("67", "Zonguldak", "Alaplı,Çaycuma,Devrek,Ereğli,Gökçebey,Kilimli,Kozlu,Merkez"),
        Triple("68", "Aksaray", "Ağaçören,Eskil,Gülağaç,Güzelyurt,Merkez,Ortaköy,Sarıyahşi,Sultanhani"),
        Triple("69", "Bayburt", "Aydıntepe,Demirözü,Merkez"),
        Triple("70", "Karaman", "Ayrancı,Başyayla,Ermenek,Kazımkarabekir,Merkez,Sarıveliler"),
        Triple("71", "Kırıkkale", "Bahşılı,Balışeyh,Çelebi,Delice,Karakeçili,Keskin,Merkez,Sulakyurt,Yahşihan"),
        Triple("72", "Batman", "Beşiri,Gercüş,Hasankeyf,Kozluk,Merkez,Sason"),
        Triple("73", "Şırnak", "Beytüşşebap,Cizre,Güçlükonak,İdil,Merkez,Silopi,Uludere"),
        Triple("74", "Bartın", "Amasra,Kurucaşile,Merkez,Ulus"),
        Triple("75", "Ardahan", "Çıldır,Damal,Göle,Hanak,Merkez,Posof"),
        Triple("76", "Iğdır", "Aralık,Karakoyunlu,Merkez,Tuzluca"),
        Triple("77", "Yalova", "Altınova,Armutlu,Çınarcık,Çiftlikköy,Merkez,Termal"),
        Triple("78", "Karabük", "Eflani,Eskipazar,Merkez,Ovacık,Safranbolu,Yenice"),
        Triple("79", "Kilis", "Elbeyli,Merkez,Musabeyli,Polateli"),
        Triple("80", "Osmaniye", "Bahçe,Düziçi,Hasanbeyli,Kadirli,Merkez,Sumbas,Toprakkale"),
        Triple("81", "Düzce", "Akçakoca,Cumayeri,Çilimli,Gölyaka,Gümüşova,Kaynaşlı,Merkez,Yığılca")
    )
}
