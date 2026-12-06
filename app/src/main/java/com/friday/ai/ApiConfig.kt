package com.friday.ai

object ApiConfig {
    // Apne laptop ka current IPv4 address yahan dalein
    const val FRIDAY_API_URL = "http://127.0.0.1:8000/agent"

    // Local testing mein empty ("") rakhein; production mein apni secret key dalein
    const val FRIDAY_API_KEY = ""

    const val CONNECT_TIMEOUT_MS = 15_000
    const val READ_TIMEOUT_MS = 120_000
}
