package dev.kestrel.devicetest

import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.runners.model.TestClass

/**
 * The code of a JUnit 4 test class that runs once for the class, outside every test: its `@BeforeClass` and `@AfterClass`
 * methods and its `@ClassRule`s. `:app`'s OwnerStoreRunnerBuilder refuses a class that has any, because the owner's store
 * guard wraps each test and so could not keep the store around that code (plan 8H, Task 10's review, I2).
 */
object ClassLevelCode {
    private val ANNOTATIONS = listOf(BeforeClass::class.java, AfterClass::class.java, ClassRule::class.java)

    /** The annotation of [testClass]'s first class-level code, as `@Name`, or null when it has none. */
    fun of(testClass: Class<*>): String? {
        val model = TestClass(testClass)
        return ANNOTATIONS.firstOrNull { model.getAnnotatedMethods(it).isNotEmpty() || model.getAnnotatedFields(it).isNotEmpty() }?.let { "@${it.simpleName}" }
    }
}
