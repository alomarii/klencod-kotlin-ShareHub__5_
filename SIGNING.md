# توقيع التطبيق (Release)

تم إنشاء مفتاح توقيع جاهز:

- الملف: `sharehub-release.jks`  (الاسم المستعار: `sharehub`)
- كلمة السر محفوظة في `keystore.properties`

## بناء نسخة موقّعة
```
./gradlew :app:assembleRelease
```
الناتج: `app/build/outputs/apk/release/app-release.apk`

## مهم
- احتفظ بنسخة احتياطية من `sharehub-release.jks` و `keystore.properties` في مكان آمن. ضياعهما يعني عدم القدرة على تحديث التطبيق لاحقاً.
- الملفان مستثنيان من Git (`.gitignore`)، لا ترفعهما إلى مستودع عام.
- للنشر على Google Play أنشئ مفتاحاً جديداً خاصاً بك: `keytool -genkeypair -alias sharehub -keyalg RSA -keysize 2048 -validity 10000 -keystore sharehub-release.jks` ثم حدّث `keystore.properties`.

## البناء في GitHub Actions
أضف هذه الأسرار (Secrets) ثم مرّرها كمتغيرات بيئة للخطوة: `KEYSTORE_PATH` و `KEYSTORE_PASSWORD` و `KEY_ALIAS` و `KEY_PASSWORD`.
