import pl.safegps.app.Protocol
fun main() {
    val key = "0123456789ABCDEF0123456789ABCDEF"
    check(Protocol.parse("GPS $key", key) == Protocol.Command.GPS)
    check(Protocol.parse("PING $key", key) == Protocol.Command.PING)
    check(Protocol.parse("STATUS $key", key) == Protocol.Command.STATUS)
    check(Protocol.parse("GPS ${key.lowercase()}", key) == Protocol.Command.GPS)
    check(Protocol.parse("GPS ${"0".repeat(32)}", key) == null)
    check(Protocol.parse("GPS $key EXTRA", key) == null)
    check(Protocol.parse("GPS $key\nGPS $key", key) == null)
    check(Protocol.parse("PING", key) == null)
    check(Protocol.parse("GPS $key", "") == null)
    check(Protocol.validNumber("+48500100200"))
    check(!Protocol.validNumber("500100200"))
    check(!Protocol.validNumber("+48 500100200"))
    check(!Protocol.allowedTime(159999, 100000))
    check(Protocol.allowedTime(160000, 100000))
    check(Protocol.allowedTime(1, 0))
    check(Protocol.newToken().matches(Regex("[0-9A-F]{32}")))
    check(Protocol.newToken() != Protocol.newToken())
    println("PASS: 17 assertions")
}
