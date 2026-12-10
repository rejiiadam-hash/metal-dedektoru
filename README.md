# Metal Dedektörü (Android)

Telefonun manyetometresiyle demir/çelik gibi manyetik metalleri algılayan uygulama.

## Otomatik güncelleme nasıl çalışır

1. Bu depoda `main` dalına her değişiklik gönderildiğinde GitHub Actions APK'yı derler.
2. APK, `v<numara>` etiketli bir GitHub Sürümü (Release) olarak yayınlanır.
3. Telefondaki uygulama her açılışta en son sürüme bakar; yeniyse "Güncelle" der,
   indirir ve Android kurulum ekranını açar. Son onayı Android güvenlik gereği kullanıcı verir.

Depo **herkese açık (public)** olmalı; aksi halde uygulama sürümleri göremez.

## İlk kurulum

1. Depodaki **Releases** bölümünden en son `metal-dedektoru-vN.apk` dosyasını telefona indir.
2. Aç, "bilinmeyen kaynaklardan yükleme" iznini ver, kur.
3. Sonraki sürümler uygulamanın içinden gelir.

## Notlar

- Tüm sürümler aynı imza anahtarıyla imzalanır. Anahtar depoda değil; GitHub
  **Settings → Secrets and variables → Actions** altında `KEYSTORE_BASE64` ve
  `KEYSTORE_PASSWORD` olarak saklanır. Anahtar değişirse güncelleme üstüne kurulamaz,
  bu yüzden yedeğini güvenli bir yerde tut.
- Yalnızca manyetik metalleri (demir, çelik, nikel) ve mıknatısları algılar.
