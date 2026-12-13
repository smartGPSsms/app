"use strict";
(() => {
    const status = document.getElementById("status");
    const open = document.getElementById("open");
    const heading = document.getElementById("heading");
    const token = location.hash.startsWith("#invite=") ? location.hash.slice(8) : "";
    if (!/^[A-Za-z0-9_-]{1,270}$/.test(token)) {
        status.textContent = "Brak ważnego zaproszenia. Możesz pobrać aplikację lub poprosić opiekuna o nowy QR.";
        return;
    }
    try {
        const raw = atob(token.replace(/-/g, "+").replace(/_/g, "/"));
        const parts = raw.split("|");
        if (parts.length !== 5 || !/^(SG2PAIR|SG3PAIR)$/.test(parts[0]) ||
            !/^[0-9a-f]{24}$/.test(parts[1]) || !/^[0-9a-f]{64}$/.test(parts[2]) ||
            !/^\+[1-9][0-9]{6,14}$/.test(parts[3]) || !/^\d{1,12}$/.test(parts[4])) throw Error();
        const expiry = Number(parts[4]);
        const now = Math.floor(Date.now() / 1000);
        if (expiry < now || expiry > now + 960) throw Error();
        heading.textContent = "Zaproszenie do SafeGPS";
        status.textContent = "Zaproszenie od numeru " + parts[3] + ". Otwórz aplikację, aby sprawdzić i zaakceptować zaproszenie.";
        // Package-scoped Chrome intent, only invoked by a deliberate click.
        // No key in an HTTP query, analytics, storage, or external request.
        open.href = "intent://pair/open?token=" + token +
            "#Intent;scheme=safegps;package=pl.safegps.app;end";
        open.hidden = false;
    } catch (_) {
        status.textContent = "Zaproszenie wygasło lub jest nieprawidłowe. Poproś o nowy kod QR.";
    }
})();
