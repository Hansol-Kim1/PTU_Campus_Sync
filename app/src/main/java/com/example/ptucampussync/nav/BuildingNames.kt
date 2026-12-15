package com.example.ptucampussync.nav

/** "IT관 302호" → 건물 "IT관", 호수 "302" 로 나누고, 건물 별칭을 알려 준다. (안드로이드 코드 없음) */
object BuildingNames {
    data class Place(val building: String, val room: String?)

    private val full = Regex("""^\s*([가-힣A-Za-z0-9 ]{1,14}?)\s*(\d{2,4})\s*호?\s*$""")

    fun parse(place: String): Place {
        val m = full.find(place.trim())
        return if (m != null) Place(m.groupValues[1].trim(), m.groupValues[2])
        else Place(place.trim(), null)
    }

    /**
     * 평택대 캠퍼스맵(ptu.ac.kr)의 건물 이름이 첫 번째, 그 뒤는 같은 건물로 보는 다른 이름들.
     * 첫 번째 이름이 이 건물의 "대표 이름"이 된다.
     */
    private val groups: List<List<String>> = listOf(
        listOf("대학본관", "본관", "본"),
        listOf("90주년기념관", "기념관", "90주년", "기"),
        listOf("100주년기념탑", "기념탑", "100주년"),
        listOf("중앙광장", "광장"),
        listOf("국제관"),
        listOf("제2국제관", "2국제관"),
        listOf("제3국제관", "3국제관"),
        listOf("정보과학관", "정"),
        listOf("인문사회관", "인"),
        listOf("대학원동", "대학원", "대"),
        listOf("예술관", "예"),
        listOf("중앙도서관", "도서관"),
        listOf("교수연구동", "교수동"),
        listOf("피어선홀", "피어선", "피"),
        listOf("이공관", "IT관", "이"),
        listOf("학생관", "학생회관", "학관"),
        listOf("문무관", "학군단", "무관"),
        listOf("제2피어선빌딩", "제2피어선", "제"),
        listOf("ICT공학관", "ICT관", "공학관", "ICT")
    )

    private fun clean(name: String) =
        name.replace(" ", "").removePrefix("평택대학교").removePrefix("평택대").lowercase()

    private fun groupOf(building: String): List<String>? {
        val b = clean(building)
        return groups.firstOrNull { g -> g.any { it.lowercase() == b } }
    }

    /** 대표 이름 (모르는 건물이면 들어온 이름 그대로) */
    fun canonical(building: String): String = groupOf(building)?.first() ?: building.trim()

    /** OpenStreetMap에서 찾아볼 이름들 */
    fun searchNames(building: String): List<String> {
        val g = groupOf(building) ?: return listOf(building.trim())
        // 한 글자 약칭, 영문만 있는 이름, "90주년"은 검색어로 쓰면 너무 많이 걸려서 뺌
        return g.filter { it.length > 1 && !it.endsWith("주년") && !it.all { c -> c.code < 128 } }
    }

    /** 같은 건물인지 비교 */
    fun matches(building: String, names: List<String>): Boolean {
        val mine = canonical(building).lowercase()
        return names.any { canonical(it).lowercase() == mine }
    }
}
