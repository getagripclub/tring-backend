package club.getagrip.tring.architecture

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Repository
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.ControllerAdvice

class LayerDependenciesTest {
    @Test
    fun `application layers depend downward and only services use repositories`() {
        val production =
            ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("club.getagrip.tring")
        val layers = production.mapNotNull { type -> type.layer()?.let { type.name to it } }.toMap()
        assertThat(layers.values).contains(*Layer.entries.toTypedArray())

        val dependencies =
            production.flatMap { type -> type.directDependenciesFromSelf }

        fun owner(type: JavaClass): String? =
            generateSequence(type) { it.enclosingClass.orElse(null) }
                .firstOrNull { it.name in layers }
                ?.name

        val violations =
            dependencies.mapNotNull { dependency ->
                val origin = owner(dependency.originClass)
                val target = owner(dependency.targetClass) ?: return@mapNotNull null
                if (origin == target) return@mapNotNull null
                val to = layers.getValue(target)
                val allowed =
                    when (origin?.let(layers::getValue)) {
                        Layer.WEB -> to == Layer.SERVICE || to == Layer.FACADE
                        Layer.FACADE -> to == Layer.SERVICE
                        Layer.SERVICE -> to == Layer.SERVICE || to == Layer.REPOSITORY
                        Layer.REPOSITORY -> to == Layer.REPOSITORY
                        null -> to != Layer.REPOSITORY
                    }
                dependency.description.takeUnless { allowed }
            }
        assertThat(violations).isEmpty()

        val edges =
            dependencies
                .mapNotNull { dependency ->
                    val origin = owner(dependency.originClass) ?: return@mapNotNull null
                    val target = owner(dependency.targetClass) ?: return@mapNotNull null
                    if (origin == target) null else origin to target
                }.groupBy({ it.first }, { it.second })
        val graph = layers.keys.associateWith { edges[it].orEmpty() }
        assertThat(findCycle(graph)).isEmpty()
    }

    private fun findCycle(graph: Map<String, List<String>>): List<String> {
        val path = linkedSetOf<String>()
        val visited = mutableSetOf<String>()

        fun visit(name: String): List<String> {
            if (name in path) return path.dropWhile { it != name } + name
            if (!visited.add(name)) return emptyList()
            path.add(name)
            graph.getValue(name).forEach { dependency ->
                val cycle = visit(dependency)
                if (cycle.isNotEmpty()) return cycle
            }
            path.remove(name)
            return emptyList()
        }

        return graph.keys.firstNotNullOfOrNull { visit(it).takeIf { cycle -> cycle.isNotEmpty() } }.orEmpty()
    }

    private fun JavaClass.layer(): Layer? =
        when {
            isAnnotatedWith(Controller::class.java) || isMetaAnnotatedWith(Controller::class.java) -> {
                Layer.WEB
            }

            isAnnotatedWith(ControllerAdvice::class.java) || isMetaAnnotatedWith(ControllerAdvice::class.java) -> {
                Layer.WEB
            }

            isAnnotatedWith(Repository::class.java) || simpleName.endsWith("Repository") || simpleName.endsWith("RepositoryKt") -> {
                Layer.REPOSITORY
            }

            isAnnotatedWith(Service::class.java) && simpleName.endsWith("Facade") -> {
                Layer.FACADE
            }

            isAnnotatedWith(Service::class.java) -> {
                Layer.SERVICE
            }

            else -> {
                null
            }
        }

    private enum class Layer {
        WEB,
        FACADE,
        SERVICE,
        REPOSITORY,
    }
}
