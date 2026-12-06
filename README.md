# مَسّاح GIS

خرائط OpenStreetMap مع مشاريع محلية، واستيراد Excel / CSV / KML / KMZ / GPX، وقياس جيوديسي (WGS84)، وتسجيل مسارات، وصور للنقاط.

## النشر على GitHub Pages
1. ارفع كل الملفات إلى جذر المستودع.
2. من Settings ثم Pages اختر: Deploy from a branch، ثم main و / (root).
3. افتح الرابط الذي يظهر (يعمل عبر HTTPS).

عند تعديل `index.html` يكفي فتح التطبيق مع وجود الإنترنت ليتحدث.

## ملف Excel
يتعرف على الأعمدة: الاسم، خط العرض / Latitude، خط الطول / Longitude، الارتفاع، ملاحظات، أو UTM (Easting / Northing / Zone).

## تطبيق أندرويد (التتبع في الخلفية)
- يبنى تلقائياً من تبويب Actions، ثم نزّل `FieldMap-apk`.
- أو افتح مجلد `android` في Android Studio بعد تشغيل `python3 android/prepare_assets.py`.
- للتوقيع الثابت أضف السرين `KEYSTORE_BASE64` و `SIGNING_PASSWORD` في Settings ثم Secrets and variables ثم Actions. بعدها ينشر APK في صفحة Releases. لا ترفع ملف المفتاح إلى المستودع.

## الملاحة والتصدير
- المسار على الطرق من خوادم OSRM العامة (FOSSGIS) ويحتاج إنترنت.
- التصدير: Shapefile (WGS84 أو UTM)، GeoJSON، KMZ، KML، GPX، Excel، CSV.

## الطبقات (رسم جديد)
- تحميل Shapefile (ملف ZIP أو ملفات shp و dbf و prj معاً) أو GeoJSON، ورسم طبقات نقاط وخطوط ومضلعات، وتعديلها وتصديرها.

## هيكل البيانات
مشروع ← Feature Dataset (بنظام إحداثيات) ← Feature Class (نقاط أو خطوط أو مضلعات). التحرير: رسم، تحديد، نقل، رؤوس، نسخ، حذف، تراجع وإعادة، وجدول بيانات قابل للتعديل.

## العمليات
دمج، طرح، تقاطع، قص بخط، تقسيم بمضلع، فتحات، توسيع، حرم (Buffer)، فصل الأجزاء، تحويل خط ومضلع. حاسبة حقول وإحصائيات وتلوين حسب حقل، وتصدير DXF وخريطة PDF.
