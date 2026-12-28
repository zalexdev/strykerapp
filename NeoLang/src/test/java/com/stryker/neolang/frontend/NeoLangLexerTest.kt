package io.neolang.frontend

import org.junit.Assert.assertEquals
import org.junit.Test

class NeoLangLexerTest {

  private fun numberOf(source: String): Double {
    val lexer = NeoLangLexer()
    lexer.setInputSource(source)
    val tokens = lexer.lex()
    assertEquals(1, tokens.size)
    assertEquals(NeoLangTokenType.NUMBER, tokens[0].tokenType)
    return tokens[0].tokenValue.value.asString().toDouble()
  }

  @Test
  fun hexLiterals() {
    assertEquals(255.0, numberOf("0xFF"), 0.0)
    assertEquals(16.0, numberOf("0x10"), 0.0)
    assertEquals(2748.0, numberOf("0xABC"), 0.0)
  }

  @Test
  fun binaryLiterals() {
    assertEquals(5.0, numberOf("0b101"), 0.0)
    assertEquals(10.0, numberOf("0b1010"), 0.0)
  }

  @Test
  fun leadingZeroDecimal() {
    assertEquals(0.5, numberOf("0.5"), 0.0)
    assertEquals(0.25, numberOf("0.25"), 0.0)
  }

  @Test
  fun octalAndDecimalStillWork() {
    assertEquals(8.0, numberOf("010"), 0.0)
    assertEquals(42.0, numberOf("42"), 0.0)
    assertEquals(1.5, numberOf("1.5"), 0.0)
  }
}
