package dev.kestrel.devicetest

import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.ClassRule
import org.junit.Test
import org.junit.rules.TestRule

class ClassLevelCodeTest {
    // Plan 8H, Task 10's review, I2: @BeforeClass, @AfterClass and @ClassRule are class-level code, as a Kotlin companion
    // declares them; a class whose code is all in its tests, @Before included, has none.
    @Test
    fun classLevelCodeIsFoundByItsAnnotation() {
        assertEquals(
            listOf("@BeforeClass", "@AfterClass", "@ClassRule", null),
            listOf(BeforeClassFixture::class.java, AfterClassFixture::class.java, ClassRuleFixture::class.java, PlainFixture::class.java).map(ClassLevelCode::of),
        )
    }

    class BeforeClassFixture {
        companion object {
            @BeforeClass
            @JvmStatic
            fun setUp() = Unit
        }
    }

    class AfterClassFixture {
        companion object {
            @AfterClass
            @JvmStatic
            fun tearDown() = Unit
        }
    }

    class ClassRuleFixture {
        companion object {
            @ClassRule
            @JvmField
            val rule: TestRule = TestRule { base, _ -> base }
        }
    }

    class PlainFixture {
        @Before
        fun before() = Unit
    }
}
