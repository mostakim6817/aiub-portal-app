package com.alphax.aiubportal.core.offline

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Rejects routes outside /Student, including encoded separators and traversal segments. */
fun isSafeStudentPortalPath(rawPath: String): Boolean {
    val candidate = rawPath.trim()
    if (candidate.isEmpty() || candidate.startsWith("//") || candidate.contains('\\')) return false
    val uri = runCatching { URI(candidate) }.getOrNull() ?: return false
    if (uri.isAbsolute || uri.rawAuthority != null || uri.rawUserInfo != null) return false
    val rawPathPart = uri.rawPath.orEmpty()
    val decodedPath = uri.path.orEmpty()
    if (!rawPathPart.startsWith("/") || rawPathPart.startsWith("//") ||
        Regex("(?i)%2f|%5c|%25").containsMatchIn(rawPathPart) ||
        decodedPath.split('/').any { it == "." || it == ".." }
    ) return false
    return decodedPath.equals("/Student", ignoreCase = true) ||
        decodedPath.startsWith("/Student/", ignoreCase = true)
}

/** A safe, compact projection of the authenticated portal Home page. */
data class OfflineHomeSnapshot(
    val studentId: String,
    val studentName: String,
    val fetchedAtMillis: Long,
    val actions: List<OfflineHomeAction>,
    val scheduleDays: List<OfflineScheduleDay>,
    val registrationSemester: String? = null,
    val profileAvatarJpegBase64: String? = null,
    val profileAttributes: List<Pair<String, String>> = emptyList()
)

data class OfflineHomeAction(
    val id: String,
    val title: String,
    /** A same-origin portal path, including its query when the portal uses one. */
    val portalPath: String
)

data class OfflineScheduleDay(
    val label: String,
    val classes: List<OfflineClassSession>,
    val noClassesText: String? = null
)

data class OfflineClassSession(
    val title: String,
    val time: String,
    val room: String,
    val portalPath: String
)

/** JSON codec deliberately persists only the fields shown in Offline Home, never the raw portal HTML. */
object OfflineHomeSnapshotCodec {
    fun encode(snapshot: OfflineHomeSnapshot): ByteArray = JSONObject().apply {
        put("version", FORMAT_VERSION)
        put("studentId", snapshot.studentId)
        put("studentName", snapshot.studentName)
        put("fetchedAtMillis", snapshot.fetchedAtMillis)
        put("registrationSemester", snapshot.registrationSemester ?: JSONObject.NULL)
        put("profileAvatarJpegBase64", snapshot.profileAvatarJpegBase64 ?: JSONObject.NULL)
        put("profileAttributes", JSONArray().apply {
            snapshot.profileAttributes.forEach { (label, value) ->
                put(JSONObject().apply {
                    put("label", label)
                    put("value", value)
                })
            }
        })
        put("actions", JSONArray().apply {
            snapshot.actions.forEach { action ->
                put(JSONObject().apply {
                    put("id", action.id)
                    put("title", action.title)
                    put("portalPath", action.portalPath)
                })
            }
        })
        put("scheduleDays", JSONArray().apply {
            snapshot.scheduleDays.forEach { day ->
                put(JSONObject().apply {
                    put("label", day.label)
                    put("noClassesText", day.noClassesText ?: JSONObject.NULL)
                    put("classes", JSONArray().apply {
                        day.classes.forEach { item ->
                            put(JSONObject().apply {
                                put("title", item.title)
                                put("time", item.time)
                                put("room", item.room)
                                put("portalPath", item.portalPath)
                            })
                        }
                    })
                })
            }
        })
    }.toString().toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): OfflineHomeSnapshot? = runCatching {
        val root = JSONObject(String(bytes, Charsets.UTF_8))
        if (root.optInt("version") != FORMAT_VERSION) return null
        val studentId = root.optString("studentId").trim()
        if (studentId.isEmpty()) return null

        val actions = buildList {
            val array = root.optJSONArray("actions") ?: JSONArray()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val path = item.optString("portalPath")
                if (isSafePortalPath(path)) {
                    add(
                        OfflineHomeAction(
                            id = item.optString("id").ifBlank { "action-$index" },
                            title = item.optString("title").ifBlank { "Portal" },
                            portalPath = path
                        )
                    )
                }
            }
        }
        val profileAttributes = buildList {
            val array = root.optJSONArray("profileAttributes") ?: JSONArray()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val label = item.optString("label").trim()
                val value = item.optString("value").trim()
                if (label.isNotBlank() && value.isNotBlank()) add(label to value)
            }
        }
        val scheduleDays = buildList {
            val array = root.optJSONArray("scheduleDays") ?: JSONArray()
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val classes = buildList {
                    val classArray = item.optJSONArray("classes") ?: JSONArray()
                    for (classIndex in 0 until classArray.length()) {
                        val session = classArray.optJSONObject(classIndex) ?: continue
                        val path = session.optString("portalPath")
                        if (isSafePortalPath(path)) {
                            add(
                                OfflineClassSession(
                                    title = session.optString("title"),
                                    time = session.optString("time"),
                                    room = session.optString("room"),
                                    portalPath = path
                                )
                            )
                        }
                    }
                }
                add(
                    OfflineScheduleDay(
                        label = item.optString("label"),
                        classes = classes,
                        noClassesText = item.optString("noClassesText")
                            .takeUnless { it.isBlank() || it == "null" }
                    )
                )
            }
        }

        OfflineHomeSnapshot(
            studentId = studentId,
            studentName = root.optString("studentName"),
            fetchedAtMillis = root.optLong("fetchedAtMillis"),
            actions = actions,
            scheduleDays = scheduleDays,
            registrationSemester = root.optString("registrationSemester")
                .takeUnless { it.isBlank() || it == "null" },
            profileAvatarJpegBase64 = root.optString("profileAvatarJpegBase64")
                .takeUnless { it.isBlank() || it == "null" },
            profileAttributes = profileAttributes
        )
    }.getOrNull()

    private fun isSafePortalPath(rawPath: String): Boolean = isSafeStudentPortalPath(rawPath)

    private const val FORMAT_VERSION = 1
}

/** Extracts a small, display-ready Home snapshot and allowlisted portal links from portal HTML. */
object OfflineHomeSnapshotParser {
    private val knownActions = listOf(
        OfflineHomeAction("courses", "Courses & Results", "/Student/Course"),
        OfflineHomeAction("registration", "Registration", "/Student/Registration"),
        OfflineHomeAction("grades", "Grade Report", "/Student/GradeReport/ByCurriculum"),
        OfflineHomeAction("offered", "Offered Courses", "/Student/Section/Offered"),
        OfflineHomeAction("curriculum", "My Curriculum", "/Student/Curriculum"),
        OfflineHomeAction("financials", "Financials", "/Student/Accounts"),
        OfflineHomeAction("profile", "My Profile", "/Student/Home/Profile"),
        OfflineHomeAction("schedule", "Class Schedule", "/Student/Home/ClassSchedule")
    )

    fun parse(
        html: String,
        studentId: String,
        fetchedAtMillis: Long = System.currentTimeMillis(),
        documentUrl: String = "https://portal.aiub.edu/Student/Home/Index/5"
    ): OfflineHomeSnapshot {
        val doc = org.jsoup.Jsoup.parse(html, documentUrl)
        val studentName = doc.selectFirst("""a.navbar-link[href*="/Student/Home/Profile"]""")
            ?.text()?.trim().orEmpty()
        val actions = extractActions(doc)
        val scheduleDays = extractSchedule(doc)
        val semester = doc.selectFirst("#SemesterDropDown option[selected]")?.text()?.trim()
            ?.takeIf { it.isNotEmpty() }

        return OfflineHomeSnapshot(
            studentId = studentId.trim(),
            studentName = studentName,
            fetchedAtMillis = fetchedAtMillis,
            actions = actions,
            scheduleDays = scheduleDays,
            registrationSemester = semester
        )
    }

    private fun extractActions(doc: org.jsoup.nodes.Document): List<OfflineHomeAction> {
        val found = LinkedHashMap<String, OfflineHomeAction>()
        val selectors = "a.list-group-item[href], #main-content a.btn[href], nav a[href]"
        for (anchor in doc.select(selectors)) {
            val title = anchor.text().replace(Regex("\\s+"), " ").trim()
            val path = toSafePortalPath(anchor.attr("href")) ?: continue
            val lowerTitle = title.lowercase()
            if (title.isBlank() || lowerTitle in setOf("log out", "logout", "notifications", "close") ||
                path.startsWith("/Login/", ignoreCase = true)) continue

            val key = path.substringBefore('?').trimEnd('/').lowercase()
            if (key.isBlank() || key == "/student/home/index/5") continue
            if (found.values.any { it.portalPath.substringBefore('?').trimEnd('/').equals(key, true) }) continue

            val id = key.removePrefix("/student/").replace(Regex("[^a-z0-9]+"), "-").trim('-')
                .ifBlank { "portal-action-${found.size}" }
            found[key] = OfflineHomeAction(id, title.take(64), path)
        }

        val discovered = found.values.toList()
        if (discovered.isEmpty()) return knownActions

        val preferred = listOf(
            "courses & results", "registration", "grade report", "grade reports",
            "offered courses", "my curriculum", "financials", "payment history",
            "class schedule", "my profile", "profile", "go to registration"
        )
        val ordered = discovered.sortedWith(
            compareBy<OfflineHomeAction> { action ->
                val normalized = action.title.lowercase()
                preferred.indexOfFirst { normalized.contains(it) }.let { if (it < 0) Int.MAX_VALUE else it }
            }.thenBy { it.title.lowercase() }
        )
        val selected = ordered.take(10).toMutableList()
        val reserved = listOfNotNull(
            knownActions.firstOrNull { it.id == "profile" },
            knownActions.firstOrNull { it.id == "schedule" }
        )
        (reserved + knownActions).forEach { fallback ->
            val fallbackPath = fallback.portalPath.substringBefore('?').trimEnd('/')
            if (selected.size < 12 && selected.none {
                    it.portalPath.substringBefore('?').trimEnd('/').equals(fallbackPath, true)
                }
            ) {
                selected += fallback
            }
        }
        return selected
    }

    private fun extractSchedule(doc: org.jsoup.nodes.Document): List<OfflineScheduleDay> {
        val panel = doc.select("#main-content .panel").firstOrNull { item ->
            item.selectFirst(".panel-heading")?.text()?.contains("class schedule", ignoreCase = true) == true
        } ?: return emptyList()
        val schedule = panel.selectFirst(".scheduleTable") ?: return emptyList()
        return schedule.children().filter { it.hasClass("row") }.mapNotNull { row ->
            val label = row.selectFirst(".col-md-2 label")?.text()?.trim().orEmpty()
            if (label.isBlank()) return@mapNotNull null
            val sessions = row.select("a[href]").mapNotNull { anchor ->
                val path = toSafePortalPath(anchor.attr("href")) ?: return@mapNotNull null
                if (!path.contains("/Student/Section", ignoreCase = true)) return@mapNotNull null
                val details = anchor.parent()?.text()?.replace(Regex("\\s+"), " ").orEmpty()
                val match = Regex("Time:\\s*(.*?)\\s+Room:\\s*(.*)", RegexOption.IGNORE_CASE).find(details)
                OfflineClassSession(
                    title = anchor.text().trim(),
                    time = match?.groupValues?.getOrNull(1)?.trim().orEmpty(),
                    room = match?.groupValues?.getOrNull(2)?.trim().orEmpty(),
                    portalPath = path
                )
            }
            val noClasses = if (sessions.isEmpty()) {
                row.selectFirst(".col-md-12")?.text()?.trim()?.takeIf { it.isNotEmpty() }
            } else null
            OfflineScheduleDay(label, sessions, noClasses)
        }.take(8)
    }

    private fun toSafePortalPath(rawHref: String): String? {
        val href = rawHref.trim()
        if (href.isBlank() || href.startsWith("#") || href.startsWith("javascript:", true)) return null
        if (href.startsWith("/") && !href.startsWith("//")) {
            return href.takeIf(::isSafeStudentPortalPath)
        }

        return runCatching {
            val uri = URI(href)
            val path = uri.rawPath.orEmpty()
            val pathAndQuery = path + (uri.rawQuery?.let { "?$it" } ?: "") + (uri.rawFragment?.let { "#$it" } ?: "")
            if ((uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
                uri.host.equals("portal.aiub.edu", ignoreCase = true) &&
                uri.rawUserInfo == null && isSafeStudentPortalPath(pathAndQuery)
            ) pathAndQuery else null
        }.getOrNull()
    }
}
