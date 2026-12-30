// SPDX-License-Identifier: AGPL-3.0-only

package com.fitbaus.bikebridge.host

import com.fitbaus.bikebridge.protocol.BridgeHttpResult

internal object ProgressionHttpRoutes {
    private val privateHeaders = mapOf("Cache-Control" to "no-store",
        "Referrer-Policy" to "no-referrer", "X-Content-Type-Options" to "nosniff",
        "X-Frame-Options" to "DENY",
        "Content-Security-Policy" to "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")

    fun matches(path: String): Boolean {
        val route = path.substringBefore('?')
        return route == "/progression" || route.startsWith("/progression/") ||
            route == "/api/v1/progression" || route.startsWith("/api/v1/progression/")
    }

    private fun reply(status: Int, reason: String, body: String, type: String = "application/json; charset=utf-8",
        extra: Map<String, String> = emptyMap()) = BridgeHttpResult(status, reason, body, type, privateHeaders + extra)

    fun unavailable() = reply(503, "Service Unavailable", """{"status":"unavailable"}""")

    fun handle(method: String, path: String, code: String?, access: ProgressionAccess,
        runtime: NativeWorkoutRuntime?): BridgeHttpResult =
        dispatch(method, path, code, access, { runtime?.athleteScope() }) { scope ->
            val target = runtime ?: return@dispatch unavailable()
            when (target.requestProgression(scope)) {
                ProgressionRequestState.UNAVAILABLE -> unavailable()
                ProgressionRequestState.FAILED -> reply(503, "Service Unavailable", """{"status":"failed"}""")
                ProgressionRequestState.LOADING -> reply(202, "Accepted", """{"status":"loading"}""",
                    extra = mapOf("Retry-After" to "2"))
                ProgressionRequestState.READY -> {
                    val snapshot = target.currentProgression(scope) ?: return@dispatch unavailable()
                    val athlete = target.activeAthlete() ?: return@dispatch unavailable()
                    if (athlete.id != scope.athleteId) return@dispatch unavailable()
                    target.requestRecommendation()
                    val body = ProgressionHttpJson.snapshot(snapshot, athlete.name, ProgressionHttpJson.learning(target, scope))
                    if (target.currentProgression(scope) !== snapshot || target.athleteScope() != scope) unavailable()
                    else reply(200, "OK", body)
                }
            }
        }

    internal fun dispatch(method: String, path: String, code: String?, access: ProgressionAccess,
        selected: () -> AthleteScope?, data: (AthleteScope) -> BridgeHttpResult): BridgeHttpResult {
        if (method != "GET") return reply(405, "Method Not Allowed", """{"status":"method_not_allowed"}""",
            extra = mapOf("Allow" to "GET"))
        if (path == "/progression" || path == "/progression/") return reply(200, "OK", page, "text/html; charset=utf-8")
        if (path != "/api/v1/progression") return reply(404, "Not Found", """{"status":"not_found"}""")
        val scope = selected() ?: return unavailable()
        if (!access.accepts(scope, code)) return reply(401, "Unauthorized", """{"status":"access_required"}""")
        val result = try { data(scope) } catch (_: Exception) { unavailable() }
        if (selected() != scope || !access.accepts(scope, code))
            return reply(401, "Unauthorized", """{"status":"access_required"}""")
        return result.copy(headers = result.headers + privateHeaders)
    }

    private val page = """
        <!doctype html>
        <html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>FitBaus Progression</title><style>
        body{font:16px system-ui,sans-serif;background:#15181d;color:#edf2f7;max-width:1000px;margin:32px auto;padding:0 16px}
        input,button{font:inherit;padding:10px;margin:4px;color:inherit;background:#252b34;border:1px solid #657184;border-radius:6px}
        pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#20252d;padding:16px;border-radius:8px}
        </style></head><body><h1>FitBaus Progression</h1>
        <p>On the bike, open Athlete Profile → Open progression in browser. Enable access and enter the displayed code.</p>
        <p>Trusted local network only. HTTP is unencrypted.</p>
        <form id="access"><label>Access code <input id="code" type="password" autocomplete="off" maxlength="12" required></label>
        <button type="submit">View progression</button><button type="button" id="clear">Disconnect</button></form>
        <p id="status" role="status"></p><pre id="data"></pre>
        <script>
        (function(){
          const form=document.getElementById('access'), input=document.getElementById('code'),
            status=document.getElementById('status'), data=document.getElementById('data');
          let generation=0, timer=null, code='';
          function stop(){generation++;clearTimeout(timer);timer=null;code='';input.value='';data.textContent='';}
          async function load(id){
            if(id!==generation)return;
            try{
              const r=await fetch('/api/v1/progression',{headers:{'X-Fitbaus-Progression-Code':code},cache:'no-store',credentials:'omit',redirect:'error'});
              if(id!==generation)return;
              if(r.status===401){stop();status.textContent='Access expired or invalid. Enter the current console code.';return;}
              if(r.status===202){status.textContent='Analyzing training history…';timer=setTimeout(function(){load(id)},2000);return;}
              if(!r.ok){data.textContent='';status.textContent='Progression temporarily unavailable. Try again.';return;}
              const result=await r.json();
              if(id!==generation)return;
              data.textContent=JSON.stringify(result,null,2);status.textContent='Progression snapshot ready.';
              timer=setTimeout(function(){load(id)},10000);
            }catch(e){if(id===generation){data.textContent='';status.textContent='Unable to reach the bike.';}}
          }
          form.addEventListener('submit',function(e){e.preventDefault();const value=input.value.trim().toUpperCase();stop();code=value;load(generation);});
          document.getElementById('clear').addEventListener('click',function(){stop();status.textContent='Disconnected.';});
        })();
        </script></body></html>
    """.trimIndent()
}
