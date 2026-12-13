package pl.safegps.app

enum class SmsChannel(val label: String) {
    DATA("Data SMS"), NORMAL("Zwykły SMS");
    companion object {
        fun read(value: String?) = entries.firstOrNull { it.name == value }
    }
}

enum class SmsMode(val label: String) {
    AUTO("AUTO — Data SMS, awaryjnie zwykły SMS"),
    DATA("Tylko Data SMS"),
    NORMAL("Tylko zwykły SMS");
    fun allows(channel: SmsChannel) = this == AUTO || name == channel.name
    fun primary() = if (this == NORMAL) SmsChannel.NORMAL else SmsChannel.DATA
    companion object {
        fun read(value: String?) = entries.firstOrNull { it.name == value } ?: AUTO
    }
}
