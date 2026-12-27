# Plastic Log

[English](README.md)

Unity Version Control (Plastic SCM) kullanan bir projeyi Rider'da Git projesi gibi gösteren ve kullandıran eklenti. Menüler İngilizcedir.

- **Log:** Commit grafiği; dal, kullanıcı, tarih, metin ve yol filtreleri; commit'teki dosyalar ve diff'leri.
- **Show History:** Dosya ve klasör geçmişi, ad değişikliklerini de izler.
- **Commit sekmesi:** Dosyaları işaretleyin, mesajı yazın, commit'leyin.
- **Dallar:** Log'un yanında dal ağacı, üst çubukta dal düğmesi, dal değiştirme ve yeni dal.
- **Fetch ve Update Project:** Dal düğmesindeki `↓3`, sizde olmayan 3 yeni commit olduğunu gösterir.
- **Merge, Cherry-Pick, Revert, label ve shelve:** Sağ tık menülerinde. Çakışmalar Rider'ın kendi penceresinde çözülür.

Resmi Unity Version Control eklentisinin yanında çalışır ve ona ihtiyaç duyar.

## Kurulum

Rider 2026.3 (build 263) veya üstü, resmi **Unity Version Control** eklentisi (Marketplace) ve Unity Version Control ile gelen `cm` programı gerekir. Yalnızca Windows'ta denendi.

### Eklenti deposundan (önerilen)

Güncellemeler IDE üzerinden kendiliğinden gelir.

1. Rider → **Settings → Plugins → ⚙ → Manage Plugin Repositories… → +**, şu adresi ekleyin:
   ```
   https://github.com/sertacdincel-byte/rider-plastic-log/releases/latest/download/updatePlugins.xml
   ```
2. **Marketplace** sekmesinde *Plastic Log*'u arayın → **Install** → Rider'ı yeniden başlatın.
3. Proje klasörü bağlı değilse **Settings → Version Control → Directory Mappings** altında "Unity Version Control" seçin.

### Diskten

1. [Releases](https://github.com/sertacdincel-byte/rider-plastic-log/releases) sayfasından `PlasticLog-<sürüm>.zip` dosyasını indirin. Zip'i açmayın.
2. **Settings → Plugins → ⚙ → Install Plugin from Disk…** → zip'i seçin → yeniden başlatın.

Bu yolla kurulunca güncellemeler kendiliğinden gelmez.

## Bilmekte fayda var

- Commit doğrudan sunucuya gider; push, amend ve satır satır commit yoktur, çünkü Plastic'te karşılıkları yok.
- Fetch yalnızca Log'u sunucudan tazeler. Update Project, Git'teki pull'dur.
- Update sırasında aynı dosya iki tarafta da değiştiyse önce sorulur. Kabul ederseniz sizinki rafa (shelve) alınır, güncelleme yapılır ve geri birleştirilir. Çakışma çıkarsa raftaki kopya siz silene kadar sunucuda kalır.
- Resmi eklentinin "Update Workspace" komutunda bu korumalar yoktur; onun yerine Update Project'i kullanın.
- Merge, cherry-pick ve revert kendiliğinden commit'lenmez; sonuç ayrı bir değişiklik listesinde bekler.
- Eklenen, taşınan ya da silinen dosyalar varken Plastic dal değiştirmez; önce commit'leyin, geri alın ya da rafa kaldırın.

## Derleme

```powershell
./build.ps1      # testleri çalıştırır, build/distributions/PlasticLog-<sürüm>.zip üretir
./release.ps1    # zip ve updatePlugins.xml ile GitHub release'i
```

Ayrıntılar ve testler [İngilizce README](README.md) içinde anlatılıyor.
