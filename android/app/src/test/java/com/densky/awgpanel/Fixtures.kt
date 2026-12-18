package com.densky.awgpanel

/** Answers of the panel: the ones quoted in docs/android-client.md, section 3, and the demo server's nine clients. */
object Fixtures {
    /** Section 3.3: four clients, exactly as the demo answers. */
    val STATUS_JSON = """
        [
          {"name": "alice", "ip": "10.8.0.2", "cfg": true, "online": true, "enabled": true, "hs": "3 сек",
           "rx": 1589392697304, "tx": 55939779912, "rin": 2400000, "rout": 800000, "active": true, "level": 4},
          {"name": "henry", "ip": "10.8.0.9", "cfg": true, "online": true, "enabled": true, "hs": "47 сек",
           "rx": 5683281920, "tx": 1094713344, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "dave", "ip": "10.8.0.5", "cfg": true, "online": false, "enabled": false, "hs": "никогда",
           "rx": 12931039232, "tx": 419430400, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "iris", "ip": "10.8.0.10", "cfg": true, "online": false, "enabled": true, "hs": "3 дн",
           "rx": 157286400, "tx": 31457280, "rin": 0, "rout": 0, "active": false, "level": 0}
        ]
    """.trimIndent()

    /** The demo server's whole list: three transfer data, one is online and idle, one is off, four are away. */
    val NINE_STATUS_JSON = """
        [
          {"name": "alice", "ip": "10.8.0.2", "cfg": true, "online": true, "enabled": true, "hs": "3 сек",
           "rx": 1589392697304, "tx": 52990245890, "rin": 2400000, "rout": 800000, "active": true, "level": 4},
          {"name": "bob", "ip": "10.8.0.3", "cfg": true, "online": true, "enabled": true, "hs": "12 сек",
           "rx": 33291079280, "tx": 8589934592, "rin": 900000, "rout": 0, "active": true, "level": 4},
          {"name": "carol", "ip": "10.8.0.4", "cfg": true, "online": true, "enabled": true, "hs": "58 сек",
           "rx": 103680081920, "tx": 3232029696, "rin": 450000, "rout": 120000, "active": true, "level": 3},
          {"name": "henry", "ip": "10.8.0.9", "cfg": true, "online": true, "enabled": true, "hs": "47 сек",
           "rx": 5683281920, "tx": 1094713344, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "dave", "ip": "10.8.0.5", "cfg": true, "online": false, "enabled": false, "hs": "никогда",
           "rx": 12931039232, "tx": 419430400, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "eve", "ip": "10.8.0.6", "cfg": true, "online": false, "enabled": true, "hs": "2 дн",
           "rx": 773940531200, "tx": 44033441792, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "frank", "ip": "10.8.0.7", "cfg": true, "online": false, "enabled": true, "hs": "5 дн",
           "rx": 1270867576, "tx": 943718400, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "grace", "ip": "10.8.0.8", "cfg": false, "online": false, "enabled": true, "hs": "никогда",
           "rx": 88080384, "tx": 12582912, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "iris", "ip": "10.8.0.10", "cfg": true, "online": false, "enabled": true, "hs": "3 дн",
           "rx": 157286400, "tx": 31457280, "rin": 0, "rout": 0, "active": false, "level": 0}
        ]
    """.trimIndent()

    /** Section 3.4. */
    val TRAFFIC_JSON = """
        {"month": "декабрь 2026", "nic": [442706690048, 40928018432], "vpn": [416627556352, 23219666944],
         "since": "26.11.2026 18:12", "clients": 3, "nic_tracked": true}
    """.trimIndent()

    /** The longest name the panel's rule allows. */
    const val LONGEST_NAME = "abcdefghijklmnopqrstuvwxyzabcdef"

    /**
     * The shape that broke the rows on a real phone: long names, double-digit addresses, a name
     * of the full length, and values of every width. The names and addresses are invented.
     */
    val LONG_STATUS_JSON = """
        [
          {"name": "laptop", "ip": "10.8.0.14", "cfg": true, "online": true, "enabled": true, "hs": "28 сек",
           "rx": 112837632, "tx": 2684354560, "rin": 433, "rout": 1900, "active": true, "level": 4},
          {"name": "workstation", "ip": "10.8.0.17", "cfg": true, "online": true, "enabled": true, "hs": "45 сек",
           "rx": 1717986918, "tx": 7194070246, "rin": 231, "rout": 974, "active": true, "level": 4},
          {"name": "mini_pc", "ip": "10.8.0.8", "cfg": true, "online": true, "enabled": true, "hs": "29 сек",
           "rx": 814964748, "tx": 411682488, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "phone", "ip": "10.8.0.3", "cfg": true, "online": true, "enabled": true, "hs": "2 мин",
           "rx": 916542054, "tx": 8804682957, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "tablet", "ip": "10.8.0.4", "cfg": true, "online": false, "enabled": true, "hs": "никогда",
           "rx": 0, "tx": 0, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "tv", "ip": "10.8.0.21", "cfg": true, "online": false, "enabled": false, "hs": "никогда",
           "rx": 0, "tx": 0, "rin": 0, "rout": 0, "active": false, "level": 0},
          {"name": "$LONGEST_NAME", "ip": "10.8.0.20", "cfg": true, "online": false, "enabled": true, "hs": "3 дн",
           "rx": 0, "tx": 0, "rin": 0, "rout": 0, "active": false, "level": 0}
        ]
    """.trimIndent()

    /** Section 3.5, with invented keys of a real length. */
    val CONFIG_TEXT = """
        [Interface]
        PrivateKey = hJ3tKQx9vPzLmW8nRcYd5aFbE2gT7uXsN1oB4iC6VfA=
        Address = 10.8.0.2/24
        DNS = 1.1.1.1, 8.8.8.8
        Jc = 4
        Jmin = 40
        Jmax = 70
        S1 = 15
        S2 = 15
        H1 = 1234567891
        H2 = 1471930578
        H3 = 1937485262
        H4 = 1000000007

        [Peer]
        PublicKey = qW8eR2tY5uI9oP3aS6dF1gH4jK7lZ0xCvB2nM5qRsE=
        PresharedKey = aB3cD5eF7gH9jK1lM3nP6qR8sT0uV2wXyZ4=
        AllowedIPs = 0.0.0.0/0
        PersistentKeepalive = 25
        Endpoint = vpn.example.com:51820
    """.trimIndent()

    const val LOGIN = "admin"
    const val PASSWORD = "demo"
}
