package com.topjohnwu.magisk.utils

import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.data.magiskdb.PolicyDao
import com.topjohnwu.magisk.core.model.su.SuPolicy
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

object AutoHideRootHelper {

    private val ANTI_BOOTLOOP_SCRIPT = """#!/system/bin/sh
COUNT_FILE="/data/adb/.boot_fail_count"
COUNT=0
[ -f "\$COUNT_FILE" ] && COUNT=\$(cat "\$COUNT_FILE" 2>/dev/null)
case "\$COUNT" in
  ''|*[!0-9]*) COUNT=0 ;;
esac
COUNT=\$((COUNT + 1))
echo "\$COUNT" > "\$COUNT_FILE"

if [ "\$COUNT" -ge 3 ]; then
  for mod in /data/adb/modules/*; do
    [ -d "\$mod" ] && touch "\$mod/disable"
  done
  echo "0" > "\$COUNT_FILE"
  reboot
  exit 0
fi

i=0
while [ \$i -lt 60 ]; do
  if [ "\$(getprop sys.boot_completed)" = "1" ]; then
    echo "0" > "\$COUNT_FILE"
    exit 0
  fi
  sleep 2
  i=\$((i + 1))
done
""".trimIndent()

    suspend fun ensureAntiBootloop(): Boolean = withContext(Dispatchers.IO) {
        val result = Shell.cmd(
            "mkdir -p /data/adb/service.d",
            "cat << 'AB_EOF' > /data/adb/service.d/anti_bootloop.sh
$ANTI_BOOTLOOP_SCRIPT
AB_EOF",
            "chmod 755 /data/adb/service.d/anti_bootloop.sh"
        ).exec()
        result.isSuccess
    }

    suspend fun syncHmaConfig(db: PolicyDao): Boolean = withContext(Dispatchers.IO) {
        val pm = AppContext.packageManager
        val hiddenApps = JSONArray()
        val seenHidden = HashSet<String>()

        for (policy in db.fetchAll()) {
            if (policy.policy == SuPolicy.ALLOW) {
                pm.getPackagesForUid(policy.uid)?.forEach { pkg ->
                    if (seenHidden.add(pkg)) hiddenApps.put(pkg)
                }
            }
        }

        val denyListOut = Shell.cmd("magisk --denylist ls").exec().out
        val targetApps = JSONArray()
        val seenTargets = HashSet<String>()
        for (line in denyListOut) {
            val pkg = line.substringBefore("|").trim()
            if (pkg.isNotEmpty() && seenTargets.add(pkg)) {
                targetApps.put(pkg)
            }
        }

        val config = JSONObject().apply {
            put("mode", "blacklist")
            put("hideAllRootApps", true)
            put("hiddenApps", hiddenApps)
            put("targetApps", targetApps)
        }

        val jsonStr = config.toString(2)
        val res = Shell.cmd(
            "mkdir -p /data/adb",
            "cat << 'HMA_EOF' > /data/adb/hma_oss_auto_config.json
$jsonStr
HMA_EOF",
            "chmod 644 /data/adb/hma_oss_auto_config.json"
        ).exec()
        res.isSuccess
    }
}
