# ARTS Retail Calculation Engine

Stateless, deterministische REST-API (Java 21, Spring Boot 3.5) die een winkelmandje doorrekent:
prijzen, promoties, loyaltypunten en btw. Het datamodel volgt ARTS POSLog / RetailTransaction in
camelCase JSON. Dit is een eerste versie.

```bash
./mvnw test                 # 37 tests, inclusief de SLA-test
./mvnw spring-boot:run      # start op :8080 met H2 in-memory en demodata
```

## Architectuur

```
api/          REST-controllers + DTO-records (CalculationRequest, RetailTransactionResponse, ...)
engine/       CalculationService (validatie, snapshot pinnen) -> CalculationEngine (pure functie)
              PromotionEvaluator, MissedPromotionEvaluator, ProRata, EvaluationContext, ConsumptionLedger
engine/rule/  Strategy pattern: QualificationCondition (trigger) en RedemptionCondition (reward),
              PromotionCompiler vertaalt een PromotionDefinition eenmalig naar strategie-objecten
index/        Timeline (bitemporeel), PriceIndex, PromotionIndex, EngineSnapshot, SnapshotHolder
ingestion/    PriceIngestionService / PromotionIngestionService (interfaces, klaar voor een
              Kafka/RabbitMQ-consumer), bulk + delta, RetentionService
persistence/  JDBC-stores (batch_size 1000), H2 standaard, PostgreSQL via profiel `postgres`
seed/         DataSeeder met historische scenario's
```

### Lock-free indexering

- Eén onveranderlijk `EngineSnapshot` (prijzen + promoties) hangt in een `AtomicReference`. Een
  berekening leest die referentie één keer en rekent volledig op dat snapshot: geen locks, geen
  database, geen I/O in het rekenpad.
- **Bulk**: schrijft naar de database, bouwt de nieuwe index naast de actieve en wisselt hem atomair
  om (shadow-index swap). **Delta**: copy-on-write, alleen de tijdlijn van het geraakte artikel wordt
  herbouwd. Schrijvers wachten alleen op elkaar, lezers wachten nooit.
- `Timeline`: per sleutel alle versies gesorteerd op `validFrom`; opzoeken is een binaire zoektocht
  gevolgd door een korte terugwaartse scan die stopt zodra geen eerder venster de tijd nog kan dekken.
- `PromotionIndex`: promoties zijn bij het bouwen al gecompileerd en geïndexeerd op trigger-artikel en
  trigger-categorie, zodat een mandje alleen relevante promoties evalueert.
- Het rekenpad werkt kolomsgewijs op arrays per orderlijn, met gedeelde `BigDecimal`-constanten en
  zonder reflectie. Requests draaien op virtual threads.

### Determinisme en time-travel

- De rekenlogica gebruikt geen klok. Alleen de validatie (7-dagenvenster), ingestion (`createdAt`) en
  retentie lezen de injecteerbare `Clock`-bean.
- Records zijn append-only. Resolutie: hoogste versie met `validFrom <= pricingTimestamp < validTo` en
  `createdAt <= calculationReferenceTime`. `calculationReferenceTime` is een optioneel requestveld en
  valt terug op `transactionTimestamp`.
- Een delta sluit het vorige venster af door een nieuwe versie met `validTo = effectiveTimestamp` toe
  te voegen en opent daarna het nieuwe venster. Het oude record blijft staan, zodat een herberekening
  met een eerdere referentietijd exact hetzelfde resultaat geeft.
- Elke orderlijn doet alleen mee aan de promotieversie die geldig was op de eigen `pricingTimestamp`.
- Bedragen zijn `BigDecimal`: tussenstappen op schaal 4, eindbedragen op schaal 2, `HALF_UP`.

## Rekenregels in deze versie

| Onderwerp | Gedrag |
|---|---|
| Volgorde | Lijnkortingen, mandkortingen, basispunten, bonuspunten. Binnen een fase: `priority` aflopend, dan `BEST_DEAL_FOR_CUSTOMER`-promoties op hun losse voordeel, dan `promotionId`. |
| Kwalificatie | `minSpendAmount` telt op de oorspronkelijke lijnbedragen van de trigger-artikelen (heel het mandje als er geen triggers zijn), ook voor artikelen die van redemptie zijn uitgesloten. |
| Hergebruik | Elke toepassing verbruikt trigger- en reward-stuks. Dure stuks worden eerst als trigger verbruikt, goedkope eerst als reward. "Koop 2, krijg 1 gratis" op hetzelfde artikel geeft bij 6 stuks 2 toepassingen; met een apart gratis artikel 3. |
| `EXCLUSIVE` | Vergrendelt de lijn voor andere kortingen en deelt één verbruiksboek met andere exclusieve promoties. Een exclusieve mandkorting sluit andere mandkortingen uit. |
| `CUMULATIVE_CASCADE` | Rekent op het al afgeprijsde bedrag. |
| `CUMULATIVE_ORIGINAL_BASE` | Rekent op de oorspronkelijke eenheidsprijs. |
| Mandkorting | Promotie zonder doelartikelen; pro rata verdeeld over de niet-vergrendelde lijnen, de afrondingscent gaat naar de grootste lijn. |
| Punten | `POINTS_PER_AMOUNT` (basis, op netto lijnbedrag), `POINTS_FIXED` en `POINTS_MULTIPLIER` (bonus). Punten raken totalen en btw niet. `stackableWithDiscounts=false` sluit afgeprijsde lijnen uit. |
| Btw | Prijzen zijn inclusief btw; btw per lijn = totaal x tarief / (100 + tarief), geaggregeerd per tarief. |
| Missed promotions | Alleen bij `CART_PREVIEW`. Een bedragsdrempel geldt als "bijna gehaald" vanaf 50%. |

## API

| Endpoint | Doel |
|---|---|
| `POST /api/v1/transactions/calculate` | Berekening (400 bij tijdstempels ouder dan 7 dagen, 422 zonder geldige prijs) |
| `POST /api/v1/ingestion/prices/bulk` | Bulk prijzen; `?replaceAll=true` vervangt alles |
| `POST /api/v1/ingestion/prices/delta` | Intraday prijswijziging (één object of een array) |
| `POST /api/v1/ingestion/promotions/bulk` | Bulk promoties |
| `POST /api/v1/ingestion/promotions/delta` | Intraday promotiewijziging |

Voorbeeld met de demodata (vervang de tijdstempel door het huidige moment):

```bash
curl -X POST localhost:8080/api/v1/transactions/calculate -H 'Content-Type: application/json' -d '{
  "transactionId": "TX-1", "transactionTimestamp": "2026-01-01T12:00:00Z",
  "calculationMode": "CART_PREVIEW", "customerContext": {"segment": "LOYALTY_MEMBER"},
  "lineItems": [
    {"lineItemNumber": 1, "itemId": "JEANS-SLIM", "categoryId": "BROEKEN", "quantity": 2},
    {"lineItemNumber": 2, "itemId": "SOKKEN-3PACK", "categoryId": "SOKKEN", "quantity": 1},
    {"lineItemNumber": 3, "itemId": "KOFFIE-CAPSULES", "categoryId": "KOFFIE", "quantity": 2}]}'
```

Een promotie in JSON:

```json
{"validFrom": "2026-01-01T00:00:00Z",
 "definition": {
   "promotionId": "BROEK-SOK", "name": "Broeken + sokken", "priority": 50,
   "qualification": {"minQuantity": 2, "triggerCategoryIds": ["BROEKEN"]},
   "reward": {"kind": "PERCENTAGE_DISCOUNT", "value": 50, "targetCategoryIds": ["SOKKEN"],
              "maxRedemptionQuantity": 1, "excludeMarkedDownItems": true},
   "recurrencePolicy": "REPEATABLE", "stackabilityPolicy": "EXCLUSIVE", "conflictResolution": "PRIORITY"}}
```

## Tests

| Eis | Testklasse |
|---|---|
| 1. Time-travel en multi-timestamp | `TimeTravelTest` |
| 2. Kwalificatie vs. redemptie, 3. hergebruik, 4. cumulativiteit | `PromotionRulesTest` |
| 5. Loyaltypunten en retour, 6. missed promotions en modi | `LoyaltyAndMissedPromotionsTest` |
| 7. Pro-rata en btw over 6%, 12%, 21% | `ProRataTaxTest` |
| 8. Bulk swap en SLA | `BulkSwapPerformanceTest` |
| REST, JDBC, herladen van de index, demodata | `ApiIntegrationTest` |

## Bekende beperkingen

- `BEST_DEAL_FOR_CUSTOMER` is een greedy keuze per promotie, geen optimalisatie over combinaties.
- Missed promotions worden alleen gemeld als een promotie nul keer is toegepast (geen "nog 1 voor de
  volgende staffel").
- `replaceAll` bij bulk verwijdert en laadt niet in één databasetransactie.
- Retouren worden doorgerekend als herberekening van de resterende lijnen; negatieve aantallen worden
  niet ondersteund.
