plugins {
	kotlin("jvm") version "2.4.21"
	id("java-library")
	id("maven-publish")
	id("nebula.release") version "19.0.10"
}

group = "org.shypl.tool"

kotlin {
	jvmToolchain(25)
}

repositories {
	mavenCentral()
	mavenLocal()
	maven("https://nexus.capjack.ru/repository/maven/")
}

dependencies {
	api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
	implementation("org.shypl.tool:tool-lang:2.0.0-SNAPSHOT")
	implementation("org.shypl.tool:tool-logging:2.0.0-SNAPSHOT")
	implementation("com.fasterxml.jackson.core:jackson-annotations:2.21")
	implementation(kotlin("reflect"))
	testImplementation(kotlin("test"))
}

java {
	withSourcesJar()
}

publishing {
	publications.create<MavenPublication>("Library") {
		from(components["java"])
	}
	val shyplMavenUrl = providers.gradleProperty("shyplMavenUrl")
	if (shyplMavenUrl.isPresent) {
		repositories.maven {
			name = "shyplMaven"
			url = uri(shyplMavenUrl.get())
			credentials(PasswordCredentials::class)
		}
	}
}

tasks.release {
	dependsOn(tasks.publish)
}

tasks.withType<PublishToMavenRepository>().configureEach {
	mustRunAfter(tasks.build, tasks.named("prepare"))
}
