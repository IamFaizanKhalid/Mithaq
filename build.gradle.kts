plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.nmcp.aggregation)
}

dependencies {
    nmcpAggregation(project(":sdk"))
}

nmcpAggregation {
    centralPortal {
        username = providers.environmentVariable("MAVEN_CENTRAL_USERNAME").orElse("")
        password = providers.environmentVariable("MAVEN_CENTRAL_PASSWORD").orElse("")
        publishingType = "AUTOMATIC"
    }
}
