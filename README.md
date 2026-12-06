# Türkçe Eklentiler

[CloudStream](https://github.com/recloudstream) için Türkçe içerik sağlayıcıları.

## Depoyu ekleme

CloudStream → **Ayarlar → Eklentiler → Depo ekle** ve şu adresi yapıştır:

```
https://raw.githubusercontent.com/bengutamga/csrepo/master/repo.json
```

## Eklentiler

| Modül | Site | Durum | Türler |
|---|---|---|---|
| `Webteizle` | https://webteizle.info | Ok | Film |
| `Hdfilmcehennemi` | https://www.hdfilmcehennemi.nl | Cloudflare | Film |

> **Webteizle:** arama, detay ve oynatıcı çalışıyor. Ancak site, bazı video
> sağlayıcılarını (Ok.Ru, FileMoon, Netu, Dzen, FHD) Cloudflare Turnstile ile
> kapatıyor; o filmlerde sadece VidMoly gibi açık kaynaklar oynatılabiliyor.
>
> **Hdfilmcehennemi:** site tüm sayfaları Cloudflare "managed challenge" ile
> koruyor; tarayıcı dışı istemciler 403 alıyor. Eklenti hazır ama bu ağdan
> doğrulanamadı.

## Geliştirme

```powershell
# tüm modüller + depo indeksi
.\build.ps1 make makePluginsJson

# tek modül
.\build.ps1 :Webteizle:make

# telefona kur
.\build.ps1 :Webteizle:deployWithAdb
```

Çıktılar: `<Modül>\build\<Modül>.cs3` ve `build\plugins.json`.

- Windows'ta `gradlew.bat` bu makinede çalışmadığı için `build.ps1` doğrudan Gradle
  dağıtımını çağırır (`JAVA_HOME`, `GRADLE_USER_HOME` proje içinde).
- Yeni eklenti: `build.gradle.kts` içeren bir klasör açmak yeterli, `settings.gradle.kts`
  otomatik dahil eder. `ExampleProvider` referans için duruyor, derlemeye dahil değil.

## Yayınlama

`master` dalına push edildiğinde GitHub Actions (`build` iş akışı) modülleri derler ve
`.cs3` + `plugins.json` dosyalarını **`builds`** dalına atar. `builds` dalı yoksa iş akışı
ilk çalışmada kendisi oluşturur.

## Lisans

Bu depodaki eklentiler kamu malıdır (public domain).
