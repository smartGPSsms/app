# SafeGPS 0.2.0 — MVP parowania QR A → B

Natywna aplikacja Android, Kotlin, Android 8+ (minSdk 26, target/compileSdk 35).
Jeden APK na oba telefony. Bez backendu, konta Google i internetu do parowania i zapytań.
Oprogramowanie w fazie MVP: pełna kompilacja APK i test na urządzeniach pozostają do wykonania.

## Instalacja / aktualizacja

Windows PowerShell, JDK 17/21, Android SDK Platform 35 (Android Studio).

```powershell
.\build.ps1
adb install -r .\app\build\outputs\apk\debug\app-debug.apk
```

Na obu urządzeniach zainstaluj ten sam APK. Gradle przy pierwszej kompilacji pobierze zależności, w tym ZXing Android Embedded 4.3.0. Na MIUI konieczna może być osobna zgoda „Instalowanie przez USB”. Wersja zachowuje applicationId pl.safegps.app. Aktualizacja wymaga podpisu identycznego z poprzednim APK; użycie tego samego komputera i debug keystore zwykle to zapewnia. Nie usuwaj istniejącej aplikacji bez rozważenia utraty danych.

**Zmiana względem 0.1.0:** stare komendy GPS/STATUS/PING i ręczna konfiguracja PIN/kodu nie są już obsługiwane. Stare powiązania nie przenoszą się, należy sparować oba telefony od nowa i zaakceptować udostępnianie. Nie ma trybu ukrytego, mechanizmu blokowania cofnięcia zgody ani ingerencji w aplikację Wiadomości.

## Pierwsze parowanie

1. A: nadaj SMS (odbiór i wysyłanie). Lokalizacja nie jest potrzebna, jeśli telefon A tylko odczytuje pozycje B.
2. B: nadaj SMS, dokładną lokalizację, lokalizację w tle („Zezwalaj zawsze”) oraz powiadomienia. Na Androidzie 11+ wybierz opcję „Zezwalaj zawsze” w ustawieniach aplikacji. Włącz lokalizację systemową. Zeskanowanie QR wymaga zgody na kamerę.
3. A: wybierz „Dodaj telefon — wygeneruj QR”; podaj **własny numer A w formacie +48…** oraz nazwę telefonu B. Numer jest zapamiętany do następnego zaproszenia. Nie musisz wpisywać numeru B. Kod ważny 15 minut.
4. B: wybierz „Skanuj QR opiekuna” i zeskanuj kod bezpośrednio z A. Sprawdź numer opiekuna, przeczytaj informację, wybierz „Akceptuję udostępnianie”. Jeśli brakuje uprawnień, nadaj je i zaakceptuj ponownie (w razie odtworzenia aktywności zeskanuj QR jeszcze raz).
5. B wysyła podpisany SMS ACK na numer A. A po odebraniu poprawnego ACK zapisuje numer nadawcy i pokazuje go pod „Sprawdzam lokalizację”. B widzi A pod „Udostępniam lokalizację”. Jeżeli ACK nie doszedł, B może ponowić potwierdzenie w czasie ważności zaproszenia. Po wygaśnięciu usuń niedokończone powiązanie i utwórz nowe.
6. A: „Zlokalizuj przez SMS”. B odbiera podpisane zapytanie, system pokazuje powiadomienie podczas pobierania pozycji, a następnie B odsyła podpisany wynik. A pokazuje współrzędne, wiek pomiaru, dokładność i baterię. „Otwórz na mapie” wymaga mapy/przeglądarki (internet może być potrzebny do pobrania mapy).
7. B nie może sprawdzić pozycji A na podstawie tego samego powiązania. Aby udostępniać pozycję w drugą stronę, potrzeba nowego QR i odrębnej zgody.

## Bezpieczeństwo i prywatność

- Każde zaproszenie ma losowy identyfikator 96-bit i osobny losowy klucz 256-bit. QR zawiera klucz: pokazuj go wyłącznie zamierzonemu użytkownikowi, nie publikuj ani nie przesyłaj zrzutu. Pierwsze poprawne ACK wykorzystuje zaproszenie po stronie A.
- Wiadomości SMS podpisane HMAC-SHA256 (tag 128-bit), kontrola typu wiadomości, numeru telefonu, świeżości, identyfikatora żądania, odrzucanie powtórzeń GPS. Limit zapytań raz na minutę na parę, jeden pomiar GPS na raz. Wymagany prawidłowy zegar obu urządzeń.
- SMS nie zapewnia poufności: współrzędne i komunikaty mogą pozostać w Wiadomościach, operator może je odczytać. A przechowuje ostatni wynik w prywatnych danych aplikacji; historia jest częścią zgody podczas parowania; istniejące powiązania wymagają jednorazowego potwierdzenia rozszerzonego zakresu. Brak szyfrowania danych w spoczynku odrębnym kluczem Keystore, brak audytu bezpieczeństwa.
- B widzi wszystkie numery, którym udostępnia pozycję. „Cofnij dostęp” działa lokalnie natychmiast, również jeżeli SMS STOP nie dotrze. Po stronie A powiązanie znika po odebraniu STOP; jeśli wiadomość nie dotrze, A może nadal widzieć starą pozycję, ale B nie odpowiada na nowe żądania. A może usunąć własną kopię.
- Brak stałej usługi w tle. Aktywne pobranie lokalizacji wymaga włączonych powiadomień. Nie wyłącza wskaźników Androida ani nie ukrywa SMS.
- Limit 30 wpisów, łącznie z oczekującymi zaproszeniami. Przy Dual SIM zapytania i potwierdzenia wychodzą domyślną kartą SMS; odpowiedzi na żądania próbują użyć karty odbierającej. Ustaw domyślną kartę SMS na obu telefonach, zgodną z numerem parowania. Każdy SMS może podlegać opłatom.

## Ograniczenia i diagnostyka

Android ogranicza pomiary lokalizacji w tle, zwłaszcza w Doze/trybie oszczędzania baterii. JobScheduler może opóźniać obsługę. Ostatnia znana pozycja jest zwracana tylko do 15 minut wieku i jest oznaczona wiekiem. Gdy nie ma wyniku, A wyświetla błąd lub oczekiwanie. Nie ma gwarancji odpowiedzi przy każdym zapytaniu. Wymuszone zatrzymanie, brak uprawnień, brak zasięgu, wyłączony telefon mogą uniemożliwić obsługę. Dostarczenie SMS nie jest potwierdzane przez API, jedynie odebranie poprawnej odpowiedzi potwierdza komunikację.

Nie ma jeszcze: internetowego kanału, FCM, automatycznego fallbacku, PIN-u ustawień, dystrybucji APK przez QR, zabezpieczeń przed odinstalowaniem, E2EE SMS, testów na sprzęcie.

## Testy

Test jednostkowy protokołu, bez Android SDK:

```powershell
kotlinc app/src/main/java/pl/safegps/app/PairProtocol.kt tests/PairProtocolTest.kt -include-runtime -d pair-tests.jar
java -jar pair-tests.jar
```

32 asercje sprawdzają format i wygaśnięcie QR, podpisy, modyfikację wiadomości, limity danych i kierunek uprawnień. Nie testują dostarczenia SMS ani działania Androida.

Test na dwóch urządzeniach (Redmi 8 i drugi telefon):
- zeskanuj QR i odrzuć: A nie uzyskuje dostępu;
- zaakceptuj: A pokazuje B, B pokazuje A wyłącznie w sekcji udostępniania;
- A pobiera pozycję B przy włączonym i wyłączonym internecie;
- sprawdź przy zablokowanym ekranie, po restarcie i po dłuższej bezczynności;
- cofnij dostęp na B, sprawdź brak kolejnych odpowiedzi;
- sprawdź powtórzenie QR i wygaśnięcie zaproszenia;
- sprawdź Dual SIM i brak domyślnej karty SMS.

Dokumentacja: https://developer.android.com/develop/sensors-and-location/location/background oraz https://github.com/journeyapps/zxing-android-embedded


## Instalacja z zaproszenia QR

- Nowy QR zawiera adres https://smartgpssms.github.io/app/ i jednorazowe zaproszenie w fragmencie URL. Strona nie wysyła zaproszenia do serwera.
- Telefon B skanuje QR zwykłym aparatem, pobiera oficjalny APK z GitHub Releases (jeśli potrzebny), zatwierdza instalację i wraca do tej samej karty przeglądarki. Przycisk Otwórz zaproszenie przekazuje dane do pakietu pl.safegps.app w Chrome.
- Alternatywnie można zeskanować ten sam QR w aplikacji; obsługiwane są też starsze kody. Zgoda na udostępnianie i wymagane powiadomienia pozostają obowiązkowe.
- Zaproszenie wygasa po 15 minutach. Nie udostępniaj adresu publicznie. Jeśli wygasło, wygeneruj nowe.
- Jednorazowo w GitHub Settings → Pages ustaw Deploy from a branch, main, /docs. Nie jest potrzebny Cloudflare ani backend. Wymagana jest wersja APK z obsługą zaproszeń URL.


## Kanał SMS i historia
W menu ☰ → Ustawienia → Kanał SMS dostępne są AUTO (domyślny), tylko Data SMS i tylko zwykły SMS. Ustawienie jest lokalne i obowiązuje obie role. AUTO próbuje Data SMS dla parowania i zapytania o położenie; jeśli brak podpisanego potwierdzenia lub odpowiedzi, system planuje pojedynczy fallback po około 90 s (Android może go opóźnić). Odpowiedź wraca kanałem zapytania. Cofnięcie dostępu w AUTO wysyła zwykły SMS zgodny ze starszymi wersjami, a podpisane cofnięcie jest akceptowane niezależnie od preferencji. Lokalna zgoda jest cofana natychmiast. Data SMS może nie pojawić się w skrzynce. Powiadomienie o lokalizacji jest wymagane, a historia ostatnich 50 zdarzeń udostępniania (bez współrzędnych) jest dostępna w menu. Deduplikacja zachowuje identyfikator zapytania; po ubiciu procesu odpowiedź z pamięci może być niedostępna i konieczne może być nowe jawne zapytanie. Obie strony muszą mieć zgodne ustawienia kanału. Obsługa Data SMS zależy od operatora i telefonu.


## Historia lokalizacji (telefon A)
W karcie obserwowanego telefonu ikona zegara otwiera osobny ekran MapLibre/OpenFreeMap z punktami i listą (24 h, 7 dni, 30 dni lub wszystkie). Nie generuje nowych zapytań GPS. Nowe parowanie obejmuje historię w jednej świadomej zgodzie. Istniejące powiązania bez zgody na historię pokazują jednorazową kartę aktualizacji zakresu na B, z wyborem potwierdzenia lub zachowania starego zakresu. Decyzja jest zapamiętana osobno dla każdej pary; wcześniejsza zgoda na historię pozostaje ważna. Nie ma dodatkowego przełącznika historii. Oba telefony muszą używać wersji obsługującej LOH; przy zachowaniu starego zakresu zwykłe LOC pozostaje kompatybilne ze starszymi wersjami. Wyłącznie podpisane odpowiedzi LOH dopasowane do aktywnego żądania są zapisywane. Historia jest lokalna na A, maksymalnie 500 odczytów / 90 dni (czyszczenie starych wpisów przy odczycie i nowym zapisie). Można ją wyczyścić z menu historii. STOP lub usunięcie pary kasuje historię razem z parą, jeśli wiadomość dotrze do A. Cofnięcie dostępu zatrzymuje kolejne odczyty natychmiast na B. Decyzja o pozostawieniu starego zakresu nie uruchamia historii. Brak rekonstrukcji poprzednich pozycji. Mapy pobierane są przez HTTPS z OpenFreeMap po otwarciu historii; dostawca może widzieć IP i obszary pobieranych kafli, nie otrzymuje listy odczytów. Internet nie jest potrzebny do SMS ani przeglądania listy. Pozycje pozostają w prywatnych danych aplikacji, bez dodatkowego szyfrowania Keystore. Powiadomienia i audyt na B nadal obowiązkowe.

## Diagnostyka SMS
Menu ☰ → Diagnostyka SMS pokazuje ostatnie 60 lokalnych zdarzeń transportu, bez numerów, współrzędnych, treści SMS i kluczy. Kod ERR zachowuje ostatnią znaną pozycję, ale wyświetla przyczynę braku nowego pomiaru na karcie telefonu. AUTO ma pojedynczy fallback zwykłego SMS po 90 s; podczas otwartej aplikacji dodatkowy zegar sprawdza termin, a w tle używany jest JobScheduler (może być opóźniony). Oba mechanizmy używają trwałego identyfikatora, aby nie wysłać dwóch fallbacków. Testy celowane SmsRegressionTest sprawdzają zapis LOC/LOH/ERR, duplikaty, usunięcie pary i warunki fallbacku. Testy nie zastępują prób z fizycznymi kartami SIM.
