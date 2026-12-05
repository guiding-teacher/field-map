# الخرائط الميدانية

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
- نسخة debug يتغير توقيعها مع كل بناء على GitHub: خذ نسخة احتياطية قبل إزالة النسخة القديمة.

## الملاحة والتصدير
- المسار على الطرق من خوادم OSRM العامة (FOSSGIS) ويحتاج إنترنت.
- التصدير: Shapefile (WGS84 أو UTM)، GeoJSON، KMZ، KML، GPX، Excel، CSV.
