package com.alphax.aiubportal.core.registration

data class RegistrationHelperCourse(
    val name: String,
    val sections: List<String>
)

data class RegistrationHelperPlan(
    val courses: List<RegistrationHelperCourse>
)

data class RegistrationHelperExecutionState(
    val enabled: Boolean = false,
    val running: Boolean = false,
    val status: String = "",
    val progress: String = ""
)
