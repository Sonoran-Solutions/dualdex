package com.dualdex

/** Text that must never reach a public report. Every entry hides the word "canary". */
internal val HOSTILE_DIAGNOSTICS_INPUTS = listOf(
    // Account labels.
    "username=canary",
    "user: canary",
    "\"user\": \"canary\"",
    "\"username\": \"canary\"",
    "raUserName = canary",
    "User ID: canary",
    "**User**: canary",
    // Request fields and secrets: spaced, quoted, and wrapped onto the next line.
    "t = canary",
    "t=\ncanary",
    "t=\r\n  canary",
    "t\n=\ncanary",
    "t=\"canary phrase\"",
    "t=\"phrase canary\"",
    "t='phrase canary'",
    "t=\"phrase\ncanary\"",
    "t=\"escaped \\\" quote\ncanary\"",
    "t=\"unterminated\ncanary",
    "\"y\": \"canary\"",
    "{\"y\":\"phrase canary\"}",
    "\"token\": \"canary\"",
    "token:\ncanary",
    "api_key = canary",
    "password = canary",
    "password:\n\ncanary",
    "secret = canary",
    "Authorization:\nBearer canary",
    "https://retroachievements.org/dorequest.php?r=login2&u=canary&t=canary",
    // Windows and UNC paths.
    "\\\\server\\share\\canary",
    "\\\\server\\my share\\canary",
    "\\Users\\canary\\data",
    "Users\\canary\\data",
    "C:\\Users\\canary\\rom.gba",
    // Android paths, URIs, and email addresses.
    "/storage/emulated/0/ROMs/canary",
    "/data/user/0/canary",
    "content://documents/canary",
    "file:///sdcard/canary",
    "canary@mail.example"
)
