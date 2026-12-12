# InsightPilot: AI-Powered Data Analytics Advisor

**Course:** Entrepreneurship and Innovation — Marks Improvement Exercise – II  
**Project Title:** AI-Powered Data Analytics Advisor  

InsightPilot examines uploaded tabular datasets (`.csv`, `.xlsx`, `.xls`), computes deterministic data profiling and quality diagnostics locally in code, scrubs personally identifiable information (PII), and uses the Gemini API to dynamically generate structured machine learning, statistical, and business recommendations tailored to each dataset.

---

## Core Features

1. **Multi-Format Dataset Upload**
   - Supports `.csv`, `.xlsx`, and `.xls` files.
   - Automatic sheet detection with an interactive **Sheet Picker** for multi-sheet Excel workbooks.
   - Also supports importing from public web/Google Sheets links and pasted CSV data, with clear error messages for empty, corrupt, or unsupported files.

2. **Deterministic Data Profiling (Calculated in Code)**
   - Automatically reads all columns and infers data types (`Integer`, `Decimal`, `Categorical`, `Boolean`, `Date/Time`, `Empty`).
   - Computes total rows, populated rows, duplicate rows, missing counts/rates, unique counts, and per-column summary statistics (`Min`, `Q1`, `Median`, `Mean`, `Q3`, `Max`, `StdDev`, `IQR Outliers`).
   - Flags **ID candidate columns**, **constant (zero-variance) columns**, **class imbalance**, and **highly correlated numeric pairs (`|r| >= 0.75`)**.
   - Calculates a transparent **0–100 Data Health Score** with its exact penalty formula and interactive charts.

3. **Privacy-Safe Dynamic Gemini API Advisory**
   - Masks names, email addresses, and phone numbers locally before sending schema statistics and sample rows to Gemini.
   - Accepts an optional user-specified **Business Goal** to steer analytical framing.
   - Returns structured JSON (with retry handling on API errors) covering:
     - Multiple analytical objectives (including **no-target unsupervised** tasks such as clustering, anomaly detection, and association rules)
     - Target variable and relevant input variables (strictly grounded in actual columns)
     - Ordered preprocessing pipeline steps
     - Ranked ML algorithms (not restricted to a fixed list) with 0–100 suitability scores, justifications citing dataset columns, and evaluation metrics
     - Single **Best Algorithm** per objective with selection justification
     - Complementary statistical and analytical techniques
     - Business applications, expected outcomes, and analytical limitations

4. **4-Tab Dashboard & Downloadable Report**
   - Clean tabs: **Data Profile**, **Quality Issues**, **Recommendations**, and **Business Insights**.
   - One-click **Export Report** generates a complete Markdown (`.md`) advisory report.

---

## Included Versions & Free Hosting Options

- **Web App (`/index.html` + `/api/recommend.js`):** Served automatically at `/` on **Vercel** or **GitHub Pages**, or via drag-and-drop on **Netlify Drop** (`https://app.netlify.com/drop`). On Vercel, add `GEMINI_API_KEY` under **Settings -> Environment Variables** and redeploy so `/api/recommend` handles AI requests automatically.
- **Android App (`/app`):** Built with Kotlin, Jetpack Compose, Material 3, and Firebase AI Logic (`Firebase.ai`). Export the APK directly from AI Studio (`Settings -> Generate APK`).
