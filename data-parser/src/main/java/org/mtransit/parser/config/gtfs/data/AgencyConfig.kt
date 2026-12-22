package org.mtransit.parser.config.gtfs.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale

@Serializable
data class AgencyConfig(
    /**
     * (Optional) Agency ID filter (useful when multiple agencies in same GTFS)
     */
    @SerialName("agency_id")
    val agencyId: String? = null, // OPT-IN filter
    /**
     * (Optional) Agency IDs filter (useful when multiple agencies in same GTFS)
     */
    @SerialName("other_agency_ids")
    val otherAgencyIds: List<String> = emptyList(), // OPT-IN filter
    @SerialName("agency_id_cleanup_regex")
    val agencyIdCleanupRegex: String? = null, // optional
    /**
     * Route type filter (integer from GTFS Static `routes.txt` > `route_type` field)
     * (useful when multiple route type in same GTFS)
     * @see [https://gtfs.org/reference/static/#routestxt]
     */
    @SerialName("target_route_type_id")
    val targetRouteTypeId: Int, // REQUIRED
    @SerialName("original_route_type_id")
    val originalRouteTypeId: Int = targetRouteTypeId, // OPTIONAL (default to target route type ID)
    @SerialName("extended_target_route_type_id")
    val extendedTargetRouteTypeId: Int? = null, // OPTIONAL
    @SerialName("other_known_route_type_ids")
    val otherKnownRouteTypeIds: List<Int> = emptyList(), // OPTIONAL (other handled route type IDs in other agency modules)
    @SerialName("agency_default_language")
    val agencyDefaultLanguage: String? = null, // optional (if not provided in agency.txt)
    @SerialName("additional_languages")
    val additionalLanguages: List<String> = emptyList(), // OPT-IN feature
    // STRINGS
    /**
     * (Optional) Default string cleaner enabled/disabled (based on language/country/field)
     */
    @SerialName("default_strings_cleaner_enabled")
    val defaultStringsCleanerEnabled: Boolean = false, // OPT-IN feature
    @SerialName("to_lower_upper_case_strings")
    val toLowerUpperCaseStrings: Boolean = false, // OPT-IN feature
    @SerialName("to_lower_upper_case_words")
    val toLowerUpperCaseWords: Boolean = false, // OPT-IN feature
    @SerialName("to_lower_upper_case_words_min_pct")
    val toLowerUpperCaseWordsMinPct: Float? = null, // OPT-IN feature
    @SerialName("ignore_upper_case_words")
    val ignoreUpperCaseWords: List<String> = emptyList(), // OPT-IN feature
    // COLOR
    /**
     * (Optional) Default color enabled/disabled for agency (based on routes colors)
     */
    @SerialName("default_color_enabled")
    val defaultColorEnabled: Boolean = false, // OPT-IN feature
    /**
     * Default color (if not extracted from routes colors)
     */
    @SerialName("default_color")
    val defaultColor: String, // REQUIRED
    // SERVICE
    @SerialName("service_id_cleanup_regex")
    val serviceIdCleanupRegex: String? = null, // optional
    @SerialName("service_id_clean_merged")
    val serviceIdCleanMerged: Boolean = false, // OPT-IN feature
    @SerialName("service_id_not_unique_allowed")
    val serviceIdNotUniqueAllowed: Boolean = false, // OPT-IN feature
    @SerialName("service_id_avoid_merge")
    val serviceIdAvoidMerge: Boolean = false, // OPT-IN feature
) {
    fun getAllLanguages(supportedLanguages: List<Locale>): List<Locale>? {
        if (supportedLanguages.isEmpty()) return null
        if (additionalLanguages.isEmpty()) return supportedLanguages
        return (supportedLanguages + additionalLanguages.map { Locale.forLanguageTag(it) }).distinct()
    }
}
