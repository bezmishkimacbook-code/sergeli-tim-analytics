# Sergeli TIM — Tahliliy Monitoring Tizimi va Telegram Bot

Maktab ma'muriyati, analitik va sinf sardorlari uchun ishlab chiqilgan yaxlit tahliliy boshqaruv platformasi. Dizayn va vizual uslub rasmiy [sergelitim.uz](https://sergelitim.uz) veb-saytiga to'liq asoslangan (Apple SF/Inter dizayn tizimi, Frosted Glass, yorug'/qorong'i mavzu).

---

## 🚀 Tizim imkoniyatlari

### 1. Mahalliy Veb-Portal (Local Web System)
* **URL:** `http://localhost:8090`
* **Umumiy monitoring:** Jami o'quvchilar, sinflar, sertifikatlar, BSB/CHSB o'rtacha ko'rsatkichlari, Chart.js interaktiv diagrammalari.
* **Sinflar & Parallellar:** 5-11 sinflar (24 ta sinf), yangi kodlar (`9-02-A`, `11-04-E`), eski harflar (`9-B`, `11-G`), oqimlar (*Aniq fan* / *Tabiiy fan*), sinf sardorlari kontaktlari.
* **O'quvchilar bazasi:** Har bir o'quvchi uchun shaxsiy ish kartasi (foto, aloqa, sertifikatlar, BSB/CHSB ballari, volontyorlik soatlari, tadbirlardagi ishtirok).
* **Sertifikatlar reyestri:** IELTS, SAT, CEFR, IT, Olimpiada va fan sertifikatlari, fayllarni biriktirish va tekshirish.
* **BSB va CHSB:** Bo'lim yuzasidan va Choraklik summativ baholash jurnali (Algebra, Geometriya, Fizika, Ingliz tili, Matematika).
* **Tadbirlar va Davomat:** Zakovat, sport ligalari, debatlar va IT hakatonlarini boshqarish, ishtirokchilar davomatini belgilash (`Qatnashdi`, `Kelmadi`, `Sababli`) va yutuqlarni qayd etish.
* **Reyting va Toplar:** Maktab, parallellar va sinflar bo'yicha Top-15 o'quvchilar va eng faol sinflar reytingi.

### 2. 5 Xil Formatdagi Kengaytirilgan Hisobotlar
Istalgan bo'limda (Maktab / Parallel / Sinf / Tadbir / O'quvchi) **«Hisobot yuklab olish»** tugmasi orqali quyidagi formatlarda eksport qilish mumkin:
1. **Excel (.xlsx)** — rangli sarlavhalar, avto-ustunlar va hisob-kitoblar bilan Apache POI orqali yaratiladi.
2. **Word (.docx)** — maktab rasmiy blanki, gerb/logo va tahliliy xulosalar bilan.
3. **PDF (.pdf)** — chop etish va imzolashga tayyor ma'muriy format.
4. **CSV (.csv)** — Google Sheets yoki tashqi tizimlarga import uchun UTF-8 BOM bilan.
5. **JSON (.json)** — to'liq tahliliy ma'lumotlar zaxirasi (backup).

### 3. Telegram Bot (@Sergeli_TIM_Analitika_bot)
* **Token:** `8514081230:AAEpqCTFKF-L-wZkZC90cBmX09_JiYWDhWs`
* **Texnologiya:** Java 21+ (Pengrad Telegram Bot API).
* **Fuzzy Parser (Xatolarni kechirish):**
  * Sinflarni eski va yangi formatda taniydi: `9-Б`, `9б`, `9-b`, `9 02 A`, `11-г`, `11-04-e`, `7 v`.
  * Harflar avtomatik konvertatsiya qilinadi (A $\rightarrow$ 01-A, B $\rightarrow$ 02-A, V $\rightarrow$ 03-A, oxirgi sinf Tabiiy $\rightarrow$ E).
  * O'quvchi ismlaridagi orfografik xatolarni (Levenshtein algoritmi bo'yicha) kechiradi.
* **Yagona xabar orqali yuborish (Tezkor rejim):**
  ```text
  /cert
  Sinf: 9-B
  O'quvchi: Sanjarova Samira
  Sertifikat: IELTS Academic 7.5
  Ball: 7.5
  Tashkilot: British Council
  [Sertifikat rasmi yoki fayli biriktiriladi]
  ```
* **O'quvchi rasmini shaxsiy kartasiga yuklash:**
  Rasmni yuborib, izohiga:
  `/photo 9-b Sanjarova Samira`

---

## 🛠️ Loyihani ishga tushirish

### Mahalliy kompyuterda:
```bash
cd /Users/apelsinoviyapelsin/.gemini/antigravity/scratch/sergeli-tim-analytics
./run.sh
```
Yoki Maven orqali:
```bash
mvn spring-boot:run
```
Brauzerda ochish: **`http://localhost:8090`**

### Bepul serverga joylashtirish (Render / Railway / Fly.io / Koyeb):
Loyiha ildizida tayyor **`Dockerfile`** mavjud.
1. GitHub reponi ochib kodni joylang (`git push`).
2. [Render.com](https://render.com) yoki [Railway.app](https://railway.app) ga ulaning.
3. Yangi Web Service yarating va Docker muhitini tanlang.
4. Port sifatida `8090` ni ko'rsating.
5. Bot va tizim 24/7 rejimda bepul serverda ishlay boshlaydi!
