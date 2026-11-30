# Zero Waste — AI Powered Smart Surplus Food Redistribution & Waste Reduction System

Full-stack implementation built on:

- **Frontend:** React (Vite)
- **Backend:** Spring Boot (Java 17+)
- **Database:** MongoDB (Spring Data MongoDB)
- **AI/ML:** Python (FastAPI + scikit-learn), called by the Spring Boot
  backend as a separate microservice

## Architecture

```
┌─────────────┐        REST/JSON        ┌────────────────────┐        REST/JSON        ┌─────────────────────┐
│   React     │ ───────────────────────▶│   Spring Boot       │ ───────────────────────▶│  Python AI Service   │
│  (Vite)     │◀───────────────────────  │   Backend (8080)    │◀───────────────────────  │   (FastAPI, 8000)    │
│  :5173      │                          │                     │                          │                      │
└─────────────┘                          └──────────┬──────────┘                          └──────────────────────┘
                                                      │
                                                      ▼
                                          ┌────────────────────┐
                                          │      MongoDB         │
                                          │       :27017         │
                                          └────────────────────┘
```

- **React** never talks to the AI service directly — it always goes through
  Spring Boot's REST API (`/api/...`), same as before.
- **Spring Boot** owns all persistence (MongoDB) and business rules
  (expiry classification, ticket generation, notifications, etc). Whenever
  an AI decision is needed, its `AIClientService` assembles the relevant
  data and calls the Python service over HTTP.
- **Python (FastAPI)** is a stateless compute service with two endpoints:
  - `POST /recommend/priority` — ranks beneficiary requests (weighted
    scoring: urgency, distance, org size, capacity, allocation history)
  - `POST /predict/surplus` — forecasts surplus food per category using a
    scikit-learn `LinearRegression` model fit on historical inventory data

This separation means the AI/ML team can iterate on the Python service (swap
in better models, add training pipelines, deploy on GPU nodes, etc.)
completely independently of the Java backend or React frontend — only the
JSON contract between them needs to stay stable.

## Project structure

```
foodshare-system/
├── backend-spring/        # Spring Boot REST API (Java 17, Maven)
│   └── src/main/java/com/foodshare/
│       ├── model/          # MongoDB documents (User, Donation, FoodRequest, Ticket, ...)
│       ├── repository/     # Spring Data MongoDB repositories
│       ├── service/        # Business logic + AIClientService (calls the Python service)
│       ├── controller/     # REST controllers
│       └── config/         # CORS, RestTemplate, global exception handling, DataSeeder
├── ai-service/             # Python AI/ML microservice (FastAPI)
│   └── app/
│       ├── main.py         # FastAPI app + routes
│       ├── schemas.py      # Pydantic request/response models
│       └── ml/
│           ├── priority.py     # Priority-Based Smart Allocation scoring
│           └── prediction.py   # scikit-learn surplus forecasting
├── frontend/                # React (Vite) — same UI as before
├── docker-compose.yml       # Runs all 4 services together
└── sample-data/
    └── sample_inventory.csv
```

## Running it locally (without Docker)

You need: **Java 17+ & Maven**, **Python 3.10+**, **Node.js 18+**, and a
**MongoDB** instance (local install or `mongod` running on default port
27017 — no manual DB/collection setup needed, Spring Boot creates
collections automatically and seeds demo data on first run).

### 1. MongoDB

```bash
# if you don't already have Mongo running locally:
docker run -d -p 27017:27017 --name foodshare-mongo mongo:7
```

### 2. Python AI service

```bash
cd ai-service
python -m venv venv && source venv/bin/activate   # Windows: venv\Scripts\activate
pip install -r requirements.txt
uvicorn app.main:app --reload --port 8000
```

Check it's up: `http://localhost:8000/health` and interactive docs at
`http://localhost:8000/docs`.

### 3. Spring Boot backend

```bash
cd backend-spring
mvn spring-boot:run
```

Runs on `http://localhost:8080`. On first startup it seeds MongoDB with the
same demo dataset used throughout development (donor, NGOs, a farm partner,
admin, sample listings, and 20 days of historical data for the AI model).
Health check: `http://localhost:8080/api/health`.

By default it looks for the AI service at `http://localhost:8000` — override
with the `AI_SERVICE_URL` env var if needed.

### 4. React frontend

```bash
cd frontend
npm install
npm run dev
```

Open `http://localhost:5173`. Vite proxies `/api/*` to the Spring Boot
backend at `:8080` (see `vite.config.js`).

## Running it all with Docker Compose

```bash
docker compose up --build
```

This starts MongoDB, the Python AI service, the Spring Boot backend, and an
nginx-served production build of the React frontend, wired together:

| Service    | URL                        |
|------------|------------------------------|
| Frontend   | http://localhost:3000        |
| Backend    | http://localhost:8080/api    |
| AI service | http://localhost:8000        |
| MongoDB    | localhost:27017              |

If another project uses host port `8080`, add `FOODSHARE_BACKEND_PORT=8081`
to a `.env` file in the project root and run `docker compose up -d backend`.
The website is available at `http://localhost:3000`, and the direct backend
URL is `http://localhost:8081/api` with this setting. If you run the Flutter app
against Docker, use `--dart-define=API_URL=http://10.0.2.2:8081` for the Android
emulator or use your computer's LAN IP on a physical device.

## Hosting a demo on Render and MongoDB Atlas

The Render Blueprint runs the React site and Spring API together on one HTTPS
URL and the Python AI service on a second free web service. The hosted site
asks for a shared demo password before showing the app or its API. Use a fresh
Atlas database and sample data for this demo.

1. Create a MongoDB Atlas **M0** cluster, preferably in Singapore. Create a
   database user with read and write access to `foodshare`. Copy the Atlas
   connection string and include `/foodshare` after the hostname and before
   any `?` options.
2. Push the deployment files and app changes to the GitHub branch you want to
   host. In Render, select **New → Blueprint**, connect that repository, and
   choose the branch. Keep the workspace on its free plan.
3. At the Blueprint prompt, set `MONGODB_URI`, `BREVO_API_KEY`, and
   `BREVO_FROM_EMAIL` using your Atlas connection string, Brevo key, and
   verified sender email. Render generates the demo password and the token
   used between the web and AI services.
4. In the Render web service, open **Connect → Outbound**. Add these IP ranges
   to Atlas **Network Access**. Redeploy `zero-waste-demo` if its first deploy
   failed before Atlas access was configured.
5. Open the `zero-waste-demo` URL. At the browser prompt, enter `demo` and the
   `DEMO_ACCESS_PASSWORD` shown in the service's Render environment settings.
   Then sign in with a seeded demo account. Check that the app loads, a new
   registration receives a code, and the AI service responds from the app.

The free services share 750 running hours per workspace each month and go
idle after 15 minutes. Allow time for the app and AI service to wake up.
Uploaded files and retrained models on Render's local disk can disappear on
restart or redeploy. [Render free plan](https://render.com/docs/free) ·
[Atlas M0 setup](https://www.mongodb.com/docs/atlas/tutorial/deploy-free-tier-cluster/)

## Testing signup email verification with Brevo

Signup starts with **Contact Name** and **Email Address**. Brevo sends a six-digit
code. Enter it to unlock the rest of the form. The backend creates the account
when the completed form is submitted with that email's verification token.
Existing and seeded accounts can sign in while you set up Brevo. Beneficiary and
farm document approval still happens in the admin dashboard. For local
development without email, set `BREVO_EMAIL_VERIFICATION_ENABLED=false`.

Run these commands in PowerShell from the project root. Use a verified Brevo
sender address and an inbox you can check for the test recipient. Keep the key
in the terminal environment.

```powershell
$brevoKey = Read-Host 'Paste your Brevo API key' -AsSecureString
$env:BREVO_API_KEY = [System.Net.NetworkCredential]::new('', $brevoKey).Password
$brevoKey.Dispose()
$env:BREVO_FROM_EMAIL = Read-Host 'Verified Brevo sender address'
$env:BREVO_TEST_TO = Read-Host 'Test recipient address'
mvn -f backend-spring/pom.xml "-Dtest=BrevoEmailSmokeIT" test
```

The Maven command sends one email with a sample code. To try signup with a real
verification code, start the Docker stack from the same terminal.

```powershell
docker compose up -d --build
```

At `http://localhost:3000/register`, enter your contact name and an unused email
address you control. Select **Send verification code**, enter the code, and select
**Verify email**. Finish the form to create the account. Codes expire in 10
minutes and allow five attempts. You can request a new code after one minute.
Once verified, you have 30 minutes to submit the form.

## Demo accounts (no password — this is a Project I prototype)

| Role                  | Email                          |
|------------------------|----------------------------------|
| Donor (Supermarket)    | perera@abcsupermarket.lk         |
| Beneficiary (NGO)      | contact@hopekitchen.lk           |
| Beneficiary (Charity)  | info@caringhands.lk              |
| Farm/Compost           | farm@greenacres.lk               |
| Administrator           | admin@foodshare.lk               |

Use the quick-login buttons on the sign-in screen, or register a new
NGO/charity/farm account via "Register here" — it lands in **Admin →
Verifications** awaiting approval.

## Trying the AI features specifically

1. Log in as the donor, go to **My Donations → Upload CSV**, and pick
   `sample-data/sample_inventory.csv`.
2. **Publish** a surplus item.
3. Log in as an NGO (`contact@hopekitchen.lk` or `info@caringhands.lk`) and
   submit a request for that item under **Available Food**.
4. Log back in as the donor → **My Donations → View Requests** on that item.
   This calls `GET /api/requests/recommendations/{itemId}`, which Spring
   Boot forwards to the Python service's `/recommend/priority` endpoint —
   you'll see the AI-ranked beneficiaries with their computed scores.
5. Check the **Impact** page — it calls `GET /api/ai/predict`, which Spring
   Boot forwards to the Python service's `/predict/surplus` endpoint,
   returning a scikit-learn-generated 7-day surplus forecast per category.

You can also call the Python service directly (bypassing Spring Boot) to
inspect it in isolation — try the interactive Swagger UI at
`http://localhost:8000/docs`.

## Notes on scope

- QR codes are rendered as a stylised placeholder pattern with the ticket's
  unique code printed on it — swapping in a real QR-generation library is a
  drop-in future enhancement on either the Spring Boot or React side.
- The priority-ranking model in `ai-service/app/ml/priority.py` is a
  transparent, auditable weighted-scoring formula rather than a trained
  classifier — appropriate for an allocation system handling essential
  resources where explainability matters. `ai-service/app/ml/prediction.py`
  does use a genuine scikit-learn model (`LinearRegression` per category).
  Both are isolated behind clear function boundaries so they can be
  upgraded to more advanced models independently.
- POS integration, mobile app, GPS route optimization, IoT monitoring, SMS/
  email notifications, blockchain transparency and multi-language support
  remain out of scope, matching the report's own "Future Work" chapter.






Role	Email
Donor (Supermarket)	perera@abcsupermarket.lk
Beneficiary (NGO)	contact@hopekitchen.lk
Beneficiary (Charity)	info@caringhands.lk
Farm/Compost	farm@greenacres.lk
Administrator	admin@foodshare.lk
