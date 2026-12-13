package br.com.gauge.wifi
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTest {
 @Test fun comparaVersoesDoGauge() {
  assertTrue(Update.compare("G6.4.1", "G6.4") > 0)
  assertTrue(Update.compare("G6.4", "G6.4.1") < 0)
  assertTrue(Update.compare("G6.4.1", "G6.4.1") == 0)
  assertTrue(Update.compare("fw-G6.5.0", "G6.4.9") > 0)
  assertTrue(Update.compare("G6.10.0", "G6.9.9") > 0)
 }
}
