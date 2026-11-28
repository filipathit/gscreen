# ARTS Retail Calculation Engine

Stateless, deterministische REST-API (Java 21, Spring Boot 3.5) die een winkelmandje doorrekent:
prijzen, promoties, loyaltypunten en btw. Het datamodel volgt ARTS POSLog / RetailTransaction in
camelCase JSON. Dit is een eerste versie.

```bash
./mvnw test                 # 43 tests, inclusief de SLA- en schaaltests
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
- `PromotionIndex`: promoties zijn bij het bouwen al gecompileerd en staan onder hun meest selectieve
  sleutel (zie "Persoonlijke coupons en schaal"), zodat een mandje alleen relevante promoties evalueert.
- `ShardedMap`: de indexen zijn onveranderlijke hashmaps in 1024 shards. Een delta kopieert alleen de
  geraakte shards, niet de hele index.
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

## Persoonlijke coupons en schaal

Een promotie met `qualification.customerId` is gebonden aan één klant. Met ook een `couponCode` is het
een persoonlijke coupon (klant én code nodig); zonder code is het een persoonlijk aanbod dat automatisch
wordt toegepast.

Elke promotieversie staat onder precies één sleutel in de index:

| Promotie | Sleutel | Kandidaat wanneer |
|---|---|---|
| Klantgebonden | `customerId` | die klant in `customerContext.customerId` staat |
| Coupon zonder klant | `couponCode` | de code in `couponCodes` staat |
| Met trigger-artikelen/-categorieën | trigger | zo'n artikel of categorie in het mandje zit |
| Alleen doelartikelen/-categorieën | doel | zo'n artikel of categorie in het mandje zit |
| Mandbreed | globaal | altijd |

Gevolgen voor missed promotions: `MISSING_COUPON_CODE` wordt gemeld voor persoonlijke coupons van de
klant die nog niet in het mandje zitten. Publieke coupons worden zonder code niet gemeld.

De engine is stateless en houdt dus geen inwisselingen bij. Een ingewisselde of ingetrokken coupon
verwijder je met een promotie-delta (`deleted: true`); een herberekening van de oorspronkelijke order
ziet de coupon dan nog steeds.

Gemeten met `PersonalCouponTest` (zonder database, 25 lijnen, 50 gewone promoties, 2 coupons per klant):

| Persoonlijke coupons | Laden | Heap | Berekening p50 / p99 | Eén delta p50 / p99 |
|---|---|---|---|---|
| 200.000 (standaard in de suite) | 1,1 s | 0,2 GB | 0,18 ms / 0,55 ms | 0,10 ms / 0,52 ms |
| 5.000.000 | 26 s | 5,4 GB | 0,16 ms / 1,0 ms | 2,7 ms / 4,1 ms |

De meting met 5 miljoen draai je zo:

```bash
./mvnw test -Dtest=PersonalCouponTest -DargLine="-Xmx12g -Dscale.promotions=5000000"
```

### SLA-test over het volledige pad

`MillionPromotionSlaTest` laadt de promoties via JDBC in een H2-database op schijf, rekent met 4 threads
in beide modi terwijl 200 delta's en een bulk van 50.000 coupons binnenkomen, en bouwt daarna de index
opnieuw op uit de database (herstart). In de gewone suite draait hij met 100.000 promoties.

Gemeten met 5.000.051 promoties (4 cores, 12 GB heap, 25 lijnen per mandje):

| Meting | Resultaat |
|---|---|
| `CART_PREVIEW` (13.493 berekeningen) | p50 0,26 ms, p99 4,7 ms, p99,9 12,3 ms, max 100 ms |
| `CHECKOUT_SETTLEMENT` (13.491 berekeningen) | p50 0,25 ms, p99 4,7 ms, p99,9 8,5 ms, max 68 ms |
| Heap voor de index | 5,7 GB (6,0 GB na herstart) |
| Eén delta, inclusief database | p50 1,8 ms, p99 8,8 ms |
| Bulk van 50.000 tijdens belasting | 3,0 s |
| Eerste keer laden via JDBC | 102 s |
| Herstart: index opbouwen uit de database | 64 s |

```bash
./mvnw test -Dtest=MillionPromotionSlaTest -DargLine="-Xmx12g -Dsla.promotions=5000000"
```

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

Een persoonlijke coupon:

```json
{"validFrom": "2026-01-01T00:00:00Z",
 "definition": {
   "promotionId": "PC-1001-VERJAARDAG", "name": "Verjaardagscoupon",
   "qualification": {"customerId": "KLANT-1001", "couponCode": "VERJAARDAG-1001", "minSpendAmount": 25},
   "reward": {"kind": "FIXED_AMOUNT_DISCOUNT", "value": 5}}}
```

## Tests

| Eis | Testklasse |
|---|---|
| 1. Time-travel en multi-timestamp | `TimeTravelTest` |
| 2. Kwalificatie vs. redemptie, 3. hergebruik, 4. cumulativiteit | `PromotionRulesTest` |
| 5. Loyaltypunten en retour, 6. missed promotions en modi | `LoyaltyAndMissedPromotionsTest` |
| 7. Pro-rata en btw over 6%, 12%, 21% | `ProRataTaxTest` |
| 8. Bulk swap en SLA | `BulkSwapPerformanceTest` |
| Persoonlijke coupons en schaal | `PersonalCouponTest` |
| SLA over het volledige pad op promotieschaal | `MillionPromotionSlaTest` |
| REST, JDBC, herladen van de index, demodata | `ApiIntegrationTest` |

## Bekende beperkingen

- `BEST_DEAL_FOR_CUSTOMER` is een greedy keuze per promotie, geen optimalisatie over combinaties.
- Missed promotions worden alleen gemeld als een promotie nul keer is toegepast (geen "nog 1 voor de
  volgende staffel").
- `replaceAll` bij bulk verwijdert en laadt niet in één databasetransactie.
- De metingen op 5 miljoen zijn gedaan met H2 op schijf, op de service-laag (zonder HTTP en JSON) en
  niet tegen PostgreSQL.
- Een herstart met 5 miljoen promoties duurt ongeveer een minuut; in die tijd kan de instantie nog niet
  rekenen. Bij opstart staan alle records ook even dubbel in het geheugen, dus reken op 12 GB heap.
- Elke bulk-aanroep kopieert alle shards die hij raakt; laad grote volumes daarom in grote batches of
  via de database bij opstart. Losse delta's hebben dit nadeel niet.
- Mandbrede promoties zonder klant, coupon, trigger of doel blijven globaal en worden voor elk mandje
  geëvalueerd; hou dat aantal klein.
- Retouren worden doorgerekend als herberekening van de resterende lijnen; negatieve aantallen worden
  niet ondersteund.
