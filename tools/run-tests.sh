#!/bin/sh
# Spustí všetky testy bez Androidu. Potrebuje javac/java (JDK 17) a kotlinc v PATH.
# org.json (na Androide je vstavaný) sa stiahne do tools/libs pri prvom spustení.
set -e
cd "$(dirname "$0")/.."
S=app/src/main/java/sk/domov/ovladanie
OUT=out/tests
JSON=tools/libs/json-20240303.jar
mkdir -p "$OUT" tools/libs
[ -f "$JSON" ] || curl -sSL -o "$JSON" https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar

javac -d "$OUT/mock" $S/tuya/TuyaDevice.java tools/MockTest.java && java -cp "$OUT/mock" MockTest
# brána (Zigbee podzariadenia cez cid): tvary požiadaviek, filtrovanie cudzích hlásení, regresia bez cid
javac -d "$OUT/gateway" $S/tuya/TuyaDevice.java tools/GatewayProtocolTest.java && java -cp "$OUT/gateway" sk.domov.ovladanie.tuya.GatewayProtocolTest
# falošná Zigbee brána 3.3 / 3.4 / 3.5: cid, CONTROL_NEW, hlásenia iných podzariadení, sledovanie, spiaci senzor
javac -d "$OUT/gwver" $S/tuya/TuyaDevice.java tools/FakeGateway.java tools/GatewayVersionsTest.java && java -cp "$OUT/gwver" sk.domov.ovladanie.tuya.GatewayVersionsTest
javac -d "$OUT/disc" $S/tuya/TuyaDiscovery.java tools/DiscoveryTest.java && java -cp "$OUT/disc" DiscoveryTest
kotlinc $S/Light.kt tools/LightTest.kt -include-runtime -d "$OUT/light.jar" 2>/dev/null && java -jar "$OUT/light.jar"
kotlinc $S/Fryer.kt tools/FryerTest.kt -include-runtime -d "$OUT/fryer.jar" 2>/dev/null && java -jar "$OUT/fryer.jar"
javac -d "$OUT/stubs" tools/stubs/android/content/*.java
PURE="$S/Schema.kt $S/Templates.kt $S/Device.kt $S/ConnFailure.kt $S/Light.kt $S/Fryer.kt $S/Found.kt $S/TuyaCloud.kt $S/Presence.kt $S/Sun.kt $S/Household.kt $S/Groups.kt $S/AllOff.kt $S/Wording.kt $S/DeviceList.kt $S/LightChannels.kt $S/Live.kt $S/SafeOff.kt $S/FryerWatch.kt $S/Backup.kt $S/Weather.kt $S/WeatherAuto.kt $S/HomeCard.kt $S/AppShare.kt $S/Http.kt $S/Zigbee.kt $S/Masked.kt $S/CommandLog.kt $S/Vault.kt $S/CloudState.kt $S/HousePresence.kt $S/GatewayRule.kt $S/GatewayScenes.kt $S/DeviceAdd.kt $S/Rooms.kt $S/TriggerText.kt $S/RuleBuilder.kt $S/TuyaImport.kt $S/TuyaRulesView.kt"
# zlyhanie pripojenia (1.84.1): druh chyby, dôvod na dlaždici, opakovanie, samoopravy (iná verzia / nový kľúč)
javac -d "$OUT/tuya" $S/tuya/TuyaDevice.java
kotlinc -cp "$OUT/stubs:$JSON:$OUT/tuya" $PURE $S/Connectivity.kt tools/ConnectivityTest.kt -include-runtime -d "$OUT/connectivity.jar" 2>/dev/null
java -cp "$OUT/connectivity.jar:$OUT/stubs:$JSON:$OUT/tuya" ConnectivityTestKt
# záloha cez Tuya cloud (1.84.3): kedy, šetrenie volaní, kódy funkcií pre príkaz, online z podrobností zariadenia
kotlinc -cp "$OUT/stubs:$JSON" $PURE $S/CloudFallback.kt tools/CloudFallbackTest.kt -include-runtime -d "$OUT/cloudfallback.jar" 2>/dev/null
java -cp "$OUT/cloudfallback.jar:$OUT/stubs:$JSON" CloudFallbackTestKt
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/SchemaTest.kt -include-runtime -d "$OUT/schema.jar" 2>/dev/null
java -cp "$OUT/schema.jar:$OUT/stubs:$JSON" SchemaTestKt
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/CloudTest.kt -include-runtime -d "$OUT/cloud.jar" 2>/dev/null
java -cp "$OUT/cloud.jar:$OUT/stubs:$JSON" CloudTestKt
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/PresenceTest.kt -include-runtime -d "$OUT/presence.jar" 2>/dev/null
java -cp "$OUT/presence.jar:$OUT/stubs:$JSON" PresenceTestKt
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/HouseholdTest.kt -include-runtime -d "$OUT/household.jar" 2>/dev/null
java -cp "$OUT/household.jar:$OUT/stubs:$JSON" HouseholdTestKt
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/GroupsAllOffTest.kt -include-runtime -d "$OUT/groupsalloff.jar" 2>/dev/null
java -cp "$OUT/groupsalloff.jar:$OUT/stubs:$JSON" GroupsAllOffTestKt
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/DeviceListTest.kt -include-runtime -d "$OUT/devicelist.jar" 2>/dev/null
java -cp "$OUT/devicelist.jar:$OUT/stubs:$JSON" DeviceListTestKt
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/LightChannelsTest.kt -include-runtime -d "$OUT/lightchannels.jar" 2>/dev/null
java -cp "$OUT/lightchannels.jar:$OUT/stubs:$JSON" LightChannelsTestKt
# upozornenia fritézy
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/FryerWatchTest.kt -include-runtime -d "$OUT/fryerwatch.jar" 2>/dev/null
java -cp "$OUT/fryerwatch.jar:$OUT/stubs:$JSON" FryerWatchTestKt
# záloha a obnovenie
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/BackupTest.kt -include-runtime -d "$OUT/backup.jar" 2>/dev/null
java -cp "$OUT/backup.jar:$OUT/stubs:$JSON" BackupTestKt
# počasie
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/WeatherTest.kt -include-runtime -d "$OUT/weather.jar" 2>/dev/null
java -cp "$OUT/weather.jar:$OUT/stubs:$JSON" WeatherTestKt
# automatická poloha počasia (1.69.8): výber zdroja, prah 5 km, cache, odpovede IP služieb
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/WeatherAutoTest.kt -include-runtime -d "$OUT/weatherauto.jar" 2>/dev/null
java -cp "$OUT/weatherauto.jar:$OUT/stubs:$JSON" WeatherAutoTestKt
# karta Domov (1.69.9): viditeľnosť častí, predvolené zapnuté, JSON, súhrn
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/HomeCardTest.kt -include-runtime -d "$OUT/homecard.jar" 2>/dev/null
java -cp "$OUT/homecard.jar:$OUT/stubs:$JSON" HomeCardTestKt
# trezor Heslá (1.69.11): šifrovanie, zlé heslo, záznamy, generátor, časovač, zamykanie, záloha
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/VaultTest.kt -include-runtime -d "$OUT/vault.jar" 2>/dev/null
java -cp "$OUT/vault.jar:$OUT/stubs:$JSON" VaultTestKt
# stav z Tuya cloudu mimo WiFi (1.69.14): zlúčenie, novší miestny zápis, popis dlaždice
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/CloudStateTest.kt -include-runtime -d "$OUT/cloudstate.jar" 2>/dev/null
java -cp "$OUT/cloudstate.jar:$OUT/stubs:$JSON" CloudStateTestKt
# „doma / nie doma“ cez internet (1.69.14): správa, staršie verzie, zlúčenie s UDP, odchod, texty
kotlinc -cp "$OUT/stubs:$JSON" $PURE $S/Events.kt $S/Meniny.kt $S/Shopping.kt $S/HouseSync.kt tools/HousePresenceTest.kt -include-runtime -d "$OUT/housepresence.jar" 2>/dev/null
java -cp "$OUT/housepresence.jar:$OUT/stubs:$JSON" HousePresenceTestKt
# jeden prepočet jasu (hodnota <-> %)
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/BrightTest.kt -include-runtime -d "$OUT/bright.jar" 2>/dev/null
java -cp "$OUT/bright.jar:$OUT/stubs:$JSON" BrightTestKt
# bezpečné hromadné vypínanie (fritéza, ohrievač, neznáme zariadenia)
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/SafeOffTest.kt -include-runtime -d "$OUT/safeoff.jar" 2>/dev/null
java -cp "$OUT/safeoff.jar:$OUT/stubs:$JSON" SafeOffTestKt
# plynulé posuvníky: obmedzovač a ochrana pred starým hlásením
kotlinc $S/Live.kt tools/LiveTest.kt -include-runtime -d "$OUT/live.jar" 2>/dev/null
java -jar "$OUT/live.jar"
# evohome (Honeywell): klient proti lokálnemu falošnému serveru s odpoveďami z evohome-async
kotlinc -cp "$JSON" $S/Evohome.kt $S/Http.kt $S/Masked.kt tools/EvohomeTest.kt -include-runtime -d "$OUT/evohome.jar" 2>/dev/null
java -cp "$OUT/evohome.jar:$JSON" EvohomeTestKt
# zdieľanie appky cez QR: odkaz, token, šifrovanie, výber zariadení
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/ShareTest.kt -include-runtime -d "$OUT/share.jar" 2>/dev/null
java -cp "$OUT/share.jar:$OUT/stubs:$JSON" ShareTestKt
# východ a západ slnka: referencie timeanddate.com / sunrise-sunset.org pre Bánovce nad Bebravou, výber polohy
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/SunTest.kt -include-runtime -d "$OUT/sun.jar" 2>/dev/null
java -cp "$OUT/sun.jar:$OUT/stubs:$JSON" SunTestKt
# fáza mesiaca: Meeus 48.2, názvy, ďalšia hlavná fáza, porovnanie s PyEphem
kotlinc $S/Moon.kt tools/MoonTest.kt -include-runtime -d "$OUT/moon.jar" 2>/dev/null
java -jar "$OUT/moon.jar"
# meniny: kalendár 366 dní, formát dátumu
kotlinc $S/Meniny.kt tools/MeninyTest.kt -include-runtime -d "$OUT/meniny.jar" 2>/dev/null
java -jar "$OUT/meniny.jar"
# nákupný zoznam
kotlinc -cp "$JSON" $S/Shopping.kt tools/ShoppingTest.kt -include-runtime -d "$OUT/shopping.jar" 2>/dev/null
java -cp "$OUT/shopping.jar:$JSON" ShoppingTestKt
# upozornenia na zmeny spoločného nákupu (1.68)
kotlinc -cp "$JSON" $S/Shopping.kt $S/ShoppingChanges.kt tools/ShoppingNotifyTest.kt -include-runtime -d "$OUT/shopnotify.jar" 2>/dev/null
java -cp "$OUT/shopnotify.jar:$JSON" ShoppingNotifyTestKt
# ranný prehľad: skladanie textu notifikácie, výpadky zdrojov, zapnuté zariadenia, plánovanie
kotlinc -cp "$OUT/stubs:$JSON" $PURE $S/Events.kt $S/Meniny.kt $S/Shopping.kt $S/MorningBrief.kt tools/MorningBriefTest.kt -include-runtime -d "$OUT/morningbrief.jar" 2>/dev/null
java -cp "$OUT/morningbrief.jar:$OUT/stubs:$JSON" MorningBriefTestKt
# udalosti a narodeniny
kotlinc -cp "$JSON" $S/Events.kt $S/Meniny.kt $S/Household.kt $S/Calendar.kt tools/EventsTest.kt -include-runtime -d "$OUT/events.jar" 2>/dev/null
java -cp "$OUT/events.jar:$JSON" EventsTestKt
# opakovanie udalostí (1.69.5): denne/týždenne/mesačne/ročne/každých N, do dátumu, upozornenia, starý formát
kotlinc -cp "$OUT/stubs:$JSON" $PURE $S/Events.kt $S/Meniny.kt $S/Shopping.kt $S/MorningBrief.kt $S/Calendar.kt tools/RecurrenceTest.kt -include-runtime -d "$OUT/recurrence.jar" 2>/dev/null
java -cp "$OUT/recurrence.jar:$OUT/stubs:$JSON" RecurrenceTestKt
# kalendár (mriežka, viditeľnosť, časované pripomienky)
kotlinc -cp "$JSON" $S/Events.kt $S/Meniny.kt $S/Household.kt $S/Calendar.kt tools/CalendarTest.kt -include-runtime -d "$OUT/calendar.jar" 2>/dev/null
java -cp "$OUT/calendar.jar:$JSON" CalendarTestKt
# synchronizácia: AES-GCM, last-writer-wins, tombstone, balenie, starý JSON
kotlinc -cp "$JSON" $S/Events.kt $S/Meniny.kt $S/Shopping.kt $S/HouseSync.kt tools/HouseSyncTest.kt -include-runtime -d "$OUT/housesync.jar" 2>/dev/null
java -cp "$OUT/housesync.jar:$JSON" HouseSyncTestKt
# súkromný chat: AES-GCM, typ správy, video/limit, náhľad, potvrdenia, záloha príloh
kotlinc -cp "$JSON" $S/HouseSync.kt $S/Chat.kt tools/ChatTest.kt -include-runtime -d "$OUT/chat.jar" 2>/dev/null
java -cp "$OUT/chat.jar:$JSON" ChatTestKt
# Zigbee cez bránu: smerovanie, senzory, trvalé spojenie (výber brán, hlásenia), cloud
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/ZigbeeTest.kt -include-runtime -d "$OUT/zigbee.jar" 2>/dev/null
java -cp "$OUT/zigbee.jar:$OUT/stubs:$JSON" ZigbeeTestKt
# Zigbee zariadenia: stmievač (jas, min/max), vypínač 1–3 s radarom prítomnosti, widget pre okruh, scény
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/ZigbeeDevicesTest.kt -include-runtime -d "$OUT/zigbeedev.jar" 2>/dev/null
java -cp "$OUT/zigbeedev.jar:$OUT/stubs:$JSON" ZigbeeDevicesTestKt
# jedálniček: zhoda surovín, ks/g, plán nákupu, zmeny plánu, Uvarené?, import receptu, návrh týždňa
kotlinc -cp "$JSON" $S/Events.kt $S/Meniny.kt $S/Shopping.kt $S/HouseSync.kt $S/Meals.kt $S/MealShop.kt $S/RecipeImport.kt $S/MealPlanner.kt tools/MealsTest.kt -include-runtime -d "$OUT/meals.jar" 2>/dev/null
java -cp "$OUT/meals.jar:$JSON" MealsTestKt
# M1: uloženie otvorených editorov (rememberSaveable) cez JSON úložiska
kotlinc -cp "$JSON" $S/Events.kt $S/Meniny.kt $S/Household.kt $S/Calendar.kt $S/Shopping.kt $S/Meals.kt $S/MealShop.kt $S/RecipeImport.kt $S/MealPlanner.kt tools/SaveableTest.kt -include-runtime -d "$OUT/saveable.jar" 2>/dev/null
java -cp "$OUT/saveable.jar:$JSON" SaveableTestKt
kotlinc -cp "$JSON" $S/Shopping.kt $S/Meals.kt $S/MealShop.kt $S/RecipeImport.kt $S/MealPlanner.kt tools/MealAutoTest.kt -include-runtime -d "$OUT/mealauto.jar" 2>/dev/null
java -cp "$OUT/mealauto.jar:$JSON" MealAutoTestKt
# import receptu z vloženého textu (reálne tvary riadkov, 2. pád → 1. pád, nerozpoznané riadky)
kotlinc -cp "$JSON" $S/Events.kt $S/Meniny.kt $S/Shopping.kt $S/HouseSync.kt $S/Meals.kt $S/RecipeImport.kt $S/Http.kt tools/RecipeImportTest.kt -include-runtime -d "$OUT/recipeimport.jar" 2>/dev/null
java -cp "$OUT/recipeimport.jar:$JSON" RecipeImportTestKt
# Scény › Diagnostika (test pravidla v bráne, 1.71.1): DP, telo /v2.0/cloud/scene/rule, space_id, running_mode, cesty volaní, chyby Tuya
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/GatewayRuleTest.kt -include-runtime -d "$OUT/gatewayrule.jar" 2>/dev/null
java -cp "$OUT/gatewayrule.jar:$OUT/stubs:$JSON" GatewayRuleTestKt
# Scény v bráne (1.73.0): tlačidlá zo schémy, okná cez polnoc, preklad na pravidlá, úprava / mazanie bez sirôt, porovnanie s cloudom, záloha
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/GatewayScenesTest.kt -include-runtime -d "$OUT/gatewayscenes.jar" 2>/dev/null
java -cp "$OUT/gatewayscenes.jar:$OUT/stubs:$JSON" GatewayScenesTestKt
# Pridať zariadenie (1.73.0): brány, podzariadenia brány z cloudu, chýbajúce, nové zariadenie s miestnosťou
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/DeviceAddTest.kt -include-runtime -d "$OUT/deviceadd.jar" 2>/dev/null
java -cp "$OUT/deviceadd.jar:$OUT/stubs:$JSON" DeviceAddTestKt
# Pripomienky (1.74.0): filtre, súkromné bez synchronizácie, splnenie, tombstone, presun, termín a príchod domov, JSON
kotlinc -cp "$OUT/stubs:$JSON" $PURE $S/Reminders.kt $S/Calendar.kt $S/Events.kt $S/HouseSync.kt $S/Meniny.kt tools/RemindersTest.kt -include-runtime -d "$OUT/reminders.jar" 2>/dev/null
java -cp "$OUT/reminders.jar:$OUT/stubs:$JSON" RemindersTestKt
# Miestnosti (1.77.0): zariadenia vo viacerých miestnostiach, migrácia 1.73–1.76, Domov, cid videné bránou, senzor pohybu
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/RoomsTest.kt -include-runtime -d "$OUT/rooms.jar" 2>/dev/null
java -cp "$OUT/rooms.jar:$OUT/stubs:$JSON" RoomsTestKt
# Tvorba pravidla krok za krokom (1.78.0): slovenské názvy hodnôt, popis pravidla, čas / Inak, výber čo ovládať, bez automatických pravidiel
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/RuleBuilderTest.kt -include-runtime -d "$OUT/rulebuilder.jar" 2>/dev/null
java -cp "$OUT/rulebuilder.jar:$OUT/stubs:$JSON" RuleBuilderTestKt
# Prevzatie pravidiel z Tuya (1.79.0): JSON z cloudu → pravidlo miestnosti, zlúčenie polovíc cez polnoc, oneskorenie, DP 101, nepodporované tvary
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/TuyaImportTest.kt -include-runtime -d "$OUT/tuyaimport.jar" 2>/dev/null
java -cp "$OUT/tuyaimport.jar:$OUT/stubs:$JSON" TuyaImportTestKt
# Domov nezapisuje do Tuya (1.84.0): poistka v klientovi, statická kontrola zdrojákov (žiadne POST / PUT / DELETE na pravidlá a scény)
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/TuyaWriteGuardTest.kt -include-runtime -d "$OUT/tuyawriteguard.jar" 2>/dev/null
java -cp "$OUT/tuyawriteguard.jar:$OUT/stubs:$JSON" TuyaWriteGuardTestKt
# Pravidlá z Tuya len na zobrazenie (1.84.0): ktoré pravidlá sa týkajú zariadenia / miestnosti, slovenský popis, hodnoty spúšťača bez áno / nie
kotlinc -cp "$OUT/stubs:$JSON" $PURE tools/TuyaRulesViewTest.kt -include-runtime -d "$OUT/tuyarulesview.jar" 2>/dev/null
java -cp "$OUT/tuyarulesview.jar:$OUT/stubs:$JSON" TuyaRulesViewTestKt
