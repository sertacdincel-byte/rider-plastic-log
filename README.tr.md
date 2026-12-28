<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="src/plugin/resources/META-INF/pluginIcon_dark.svg">
  <img src="src/plugin/resources/META-INF/pluginIcon.svg" width="96" height="96" alt="Plastic Log ikonu">
</picture>

# Plastic Log

**Unity Version Control'ü (Plastic SCM) Rider'da Git gibi kullan.**

[![Son sürüm](https://img.shields.io/github/v/release/sertacdincel-byte/rider-plastic-log?label=s%C3%BCr%C3%BCm&color=3574F0)](https://github.com/sertacdincel-byte/rider-plastic-log/releases/latest) ![Rider 2026.3+](https://img.shields.io/badge/Rider-2026.3%2B-6C707E)

<a href="README.md">English</a> · <b>Türkçe</b>

[Kurulum](#kurulum) · [Kullanım](#kullanım) · [Sorun giderme](#sorun-giderme) · [Değişiklikler](CHANGELOG.md)

</div>

## Ne işe yarar

Rider'ın Git için çok iyi araçları var: Log, Commit sekmesi, branch ağacı. Bu eklenti onları Unity Version Control projelerine de getirir. Resmi Unity Version Control eklentisinin yanında çalışır ve ona ihtiyaç duyar; yerel değişiklikler, geri alma ve burada yazmayan her şey resmi eklentide kalır. Menüler İngilizcedir.

## Özellikler

| Özellik | Ne sağlar |
|---|---|
| **Log** | Commit grafiği; branch, kullanıcı, tarih, metin ve yol filtreleri; her changeset'in dosyaları ve diff'leri |
| **Show History** | Dosya ya da klasör geçmişi; ad değişikliklerini de izler |
| **Commit sekmesi** | Dosyaları işaretle, mesajı yaz, commit'le |
| **Branch'ler** | Log'un yanında ağaç, üst çubukta düğme; branch değiştirme ve oluşturma |
| **Fetch ve Update Project** | Branch düğmesindeki `↓3`, sende olmayan üç changeset var demektir |
| **Merge ve fazlası** | Merge, cherry-pick, revert, label ve shelve; conflict'ler Rider'ın kendi penceresinde |

## Gereksinimler

| Ne | Sürüm ya da ayrıntı |
|---|---|
| **Rider** | 2026.3 (build 263) veya üstü |
| **Resmi eklenti** | Marketplace'ten **Unity Version Control** |
| **İstemci** | Unity Version Control ile gelen `cm` |
| **İşletim sistemi** | Yalnızca Windows'ta denendi |

## Kurulum

### Önerilen: eklenti deposundan

Bir kez kur, güncellemeler Rider üzerinden kendiliğinden gelsin.

1. Rider'da **Settings → Plugins** ekranını aç, üstteki **⚙** simgesine tıkla ve **Manage Plugin Repositories…** seç.
2. **+** düğmesine bas, şu adresi yapıştır ve **OK** de:

   ```
   https://github.com/sertacdincel-byte/rider-plastic-log/releases/latest/download/updatePlugins.xml
   ```

3. **Marketplace** sekmesinde **Plastic Log** ara ve **Install**'a bas.
4. Rider'ı yeniden başlat.

**0.6.0'dan eski bir sürüm mü kurulu?** 0.6.0 yeni bir eklenti kimliği taşıdığı için Rider onu kendiliğinden güncellemez. Yukarıdaki adımları bir kez uygula, yeni sürüm eskisinin yerine geçer.

**Çalışıyor mu?** **Log**'u aç: çalışma alanının changeset'leri görünmeli. Görünmüyorsa **Settings → Version Control → Directory Mappings** altında proje klasörünü "Unity Version Control"e bağla.

<details>
<summary><b>Zip dosyasından kurulum</b></summary>

<br>

1. [Son sürümden](https://github.com/sertacdincel-byte/rider-plastic-log/releases/latest) `PlasticLog-<sürüm>.zip` dosyasını indir. Zip'i açma.
2. **Settings → Plugins → ⚙ → Install Plugin from Disk…** seç ve zip'i göster.
3. Rider'ı yeniden başlat.

Bu yolla güncellemeler kendiliğinden gelmez.

</details>

<details>
<summary><b>Kaldırma</b></summary>

<br>

**Settings → Plugins → Installed → Plastic Log → Uninstall**, ardından Rider'ı yeniden başlat.

</details>

## Kullanım

| Yapmak istediğin | Yeri |
|---|---|
| Branch değiştirmek, oluşturmak ya da merge etmek | Log'un yanındaki ağaçta sağ tık ya da üst çubuktaki branch düğmesi |
| Changeset'ten branch, cherry-pick, revert ya da label | Log'da changeset'e sağ tık |
| Commit'lemek | **Commit** sekmesi |
| En yeni değişiklikleri almak | Üst çubukta **Update Project** |
| Sadece geçmişi yenilemek | **Fetch**: branch düğmesinin listesinde ya da Unity Version Control menüsünde |
| Değişiklikleri rafa kaldırmak | Commit sekmesinde sağ tık → **Shelve on Server...** |
| Shelve'i geri almak, conflict çözmek, merge'i iptal etmek | Unity Version Control menüsü |

## Bilmekte fayda var

- **Commit doğrudan sunucuya gider.** Push, amend ve satır satır commit yoktur, çünkü Plastic'te karşılıkları yok.
- **Merge, cherry-pick ve revert kendiliğinden commit'lenmez.** Sonuç ayrı bir değişiklik listesinde bekler. Yenisine başlamadan öncekini bitir ya da iptal et.
- **Update Project değişikliklerini korur.** Bir dosya iki tarafta da değiştiyse önce sorulur; seninki rafa (shelve) alınır, çalışma alanı güncellenir ve raf geri merge edilir. İkisi de aynı yeri değiştirdiyse raftaki kopya sen silene kadar sunucuda kalır.
- **Resmi eklentinin "Update Workspace" komutunu değil, Update Project'i kullan.** Diğerinde bu korumalar yok.
- Eklenen, taşınan, silinen ya da checkout edilmiş bir şey varken Plastic branch değiştirmez. Önce commit'le, geri al ya da rafa kaldır. Düzenlenen dosyalar yerinde kalır.
- Log, 1873 numaralı changeset'i `00001873` olarak gösterir. "Go to" bu biçimi ister; metin filtresi `1873`'ü de kabul eder.
- Adı değişmiş bir dosyanın geçmişi ilk seferde daha uzun sürer.

Davranışın ayrıntıları [geliştirme notlarında](docs/DEVELOPMENT.md#behaviour-in-detail) (İngilizce).

## Sorun giderme

| Belirti | Çözüm |
|---|---|
| Log boş ya da yok | **Settings → Version Control → Directory Mappings** altında proje klasörünü "Unity Version Control"e bağla. |
| Commit sekmesi yerine eski check-in penceresi açılıyor | Kurulu resmi eklenti sürümü uymuyor. Nedeni `idea.log`'da yazar. |
| Branch değiştirme, merge ya da güncelleme reddediliyor | Mesaj engel olan dosyaları yazar. Onları commit'le, geri al ya da rafa kaldır ve yeniden dene. |
| Log'un yanında branch ağacı yok | Projede Git kökleri de varsa orada Git'in kendi ağacı kalır. |
| *Plastic Log* Marketplace sekmesinde çıkmıyor | **Manage Plugin Repositories…** altındaki adresi ve bilgisayarının github.com'a erişebildiğini kontrol et. |

Çözülmedi mi? **Help → Show Log in Explorer** ile `idea.log`'u aç, `plasticlog` ara ve [bir issue aç](https://github.com/sertacdincel-byte/rider-plastic-log/issues).

## Geliştirme

Derleme, sürüm çıkarma ve kodun nasıl çalıştığı: [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) (İngilizce). Sürümlerdeki değişiklikler: [CHANGELOG.md](CHANGELOG.md) (İngilizce).
