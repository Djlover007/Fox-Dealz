"""Trägt Berechtigungen, Dienst, Empfänger, Shop-Browser und Teilen-Ziel ins AndroidManifest ein."""
import sys

p = sys.argv[1]
s = open(p, encoding="utf-8").read()

perms = ["POST_NOTIFICATIONS", "REQUEST_INSTALL_PACKAGES", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_SPECIAL_USE",
         "RECEIVE_BOOT_COMPLETED", "WAKE_LOCK", "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", "ACCESS_NETWORK_STATE",
         "USE_FULL_SCREEN_INTENT", "VIBRATE"]
perm_xml = "".join('    <uses-permission android:name="android.permission.%s" />\n' % x for x in perms if ('android.permission.%s"' % x) not in s)

queries = """    <queries>
        <intent>
            <action android:name="android.intent.action.VIEW" />
            <data android:scheme="https" />
        </intent>
        <package android:name="com.amazon.mShop.android.shopping" />
        <package android:name="de.foxrechnung.app" />
    </queries>
"""

app_parts = """        <service
            android:name=".MonitorService"
            android:exported="false"
            android:foregroundServiceType="specialUse">
            <property
                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="Preis- und Verfügbarkeitsüberwachung von Shops, vom Nutzer eingeschaltet" />
        </service>
        <receiver
            android:name=".BootReceiver"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
            </intent-filter>
        </receiver>
        <activity
            android:name=".AlarmActivity"
            android:exported="false"
            android:showWhenLocked="true"
            android:turnScreenOn="true"
            android:excludeFromRecents="true"
            android:launchMode="singleTop"
            android:theme="@android:style/Theme.Material.NoActionBar.Fullscreen" />
        <receiver
            android:name=".DealzWidget"
            android:exported="true"
            android:label="Fox Dealz">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
            </intent-filter>
            <meta-data
                android:name="android.appwidget.provider"
                android:resource="@xml/dealz_widget_info" />
        </receiver>
        <activity
            android:name=".CheckoutActivity"
            android:exported="false"
            android:showWhenLocked="true"
            android:turnScreenOn="true"
            android:launchMode="singleTop"
            android:configChanges="orientation|screenSize|keyboardHidden"
            android:windowSoftInputMode="adjustResize"
            android:theme="@android:style/Theme.Material.NoActionBar" />
        <activity
            android:name=".ShopBrowserActivity"
            android:exported="false"
            android:configChanges="orientation|screenSize|keyboardHidden"
            android:theme="@android:style/Theme.Material.NoActionBar" />
"""

share = """
            <intent-filter>
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>"""

assert "</application>" in s and "</manifest>" in s
s = s.replace("</application>", app_parts + "    </application>", 1)
s = s.replace("</manifest>", perm_xml + queries + "</manifest>", 1)

# Teilen-Ziel an die MainActivity hängen (nach ihrem ersten intent-filter)
i = s.find('android:name=".MainActivity"')
if i < 0:
    i = s.find("MainActivity")
assert i >= 0, "MainActivity nicht im Manifest"
j = s.find("</intent-filter>", i)
assert j >= 0
j += len("</intent-filter>")
s = s[:j] + share + s[j:]

open(p, "w", encoding="utf-8").write(s)
print("Manifest angepasst")
