package com.example.weatherwidget

/** Fixed settings. The API keys and location are entered in the app; see [AppSettings]. */
object Config {
    /** How often the widget fetches new data and redraws. */
    const val UPDATE_INTERVAL_MINUTES = 60L

    /**
     * Sent to the National Weather Service, which asks every app to identify itself, ideally with
     * a way to contact its developer. To add one, put an email or web address in the brackets.
     */
    const val NWS_USER_AGENT = "(Simple Weather Widget for Android Homebrew Project, https://github.com/tomboulay/Simple-Android-Weather-App)"
}
