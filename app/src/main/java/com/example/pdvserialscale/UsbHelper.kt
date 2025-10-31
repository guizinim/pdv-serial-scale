package com.example.pdvserialscale

import android.util.Log

object UsbHelper {
    
    /**
     * Parser de Peso baseado na documentação técnica
     * Protocolo ASCII com delimitadores STX (02H) e CR (0DH)
     */
    fun parsePeso(data: ByteArray): Double? {
        // PROTOCOLO PRT3: [STX][PPPPP][ETX]
        // STX = 0x02, ETX = 0x03, PPPPP = 5 dígitos (ex: "00784" = 0.784 kg)
        
        if (data.size >= 7 && data[0].toInt() == 0x02 && data[data.size - 1].toInt() == 0x03) {
            // Formato PRT3 confirmado!
            val pesoStr = data.sliceArray(1 until data.size - 1).toString(Charsets.US_ASCII)
            
            // Se tem 5 dígitos, converter: PPPPP (ex: "00784" = 0.784)
            if (pesoStr.length == 5 && pesoStr.all { it.isDigit() }) {
                val parteInteira = pesoStr.substring(0, 1).toIntOrNull() ?: 0
                val parteDecimal = pesoStr.substring(1).toIntOrNull() ?: 0
                val peso = parteInteira + parteDecimal / 1000.0
                Log.d("UsbHelper", "✅ PRT3: '$pesoStr' = $peso kg")
                return peso
            } else {
                Log.d("UsbHelper", "PRT3: formato inválido '$pesoStr'")
            }
        }
        
        val raw = String(data).trim()
        
        // Log para debug
        Log.d("UsbHelper", "Parsing raw data: $raw")
        
        // Tentar diferentes delimitadores
        val patterns = listOf(
            Pair('\u0002', '\r'),  // STX + CR (padrão Toledo)
            Pair('\u0002', '\n'),  // STX + LF
            Pair('*', '\r'),       // Asterisco + CR
            Pair('*', '\n'),       // Asterisco + LF
            Pair('+', '\r'),       // Plus + CR
            Pair('+', '\n'),       // Plus + LF
            Pair(null, '\r'),      // Apenas CR (sem delimitador de início)
            Pair(null, '\n'),      // Apenas LF (sem delimitador de início)
            Pair(null, null)       // Sem delimitadores
        )
        
        for ((startChar, endChar) in patterns) {
            var payload = raw
            
            // Extrair entre delimitadores se existirem
            if (startChar != null && endChar != null) {
                val start = raw.indexOf(startChar)
                val end = raw.indexOf(endChar)
                if (start >= 0 && end > start) {
                    payload = raw.substring(start + 1, end).trim()
                } else {
                    continue
                }
            } else if (endChar != null) {
                val end = raw.indexOf(endChar)
                if (end > 0) {
                    payload = raw.substring(0, end).trim()
                }
            }
            
            if (payload.isEmpty()) continue
            
            // Remover caracteres de status ('S' para estável, 'I' para instável, 'U' para instável)
            var pesoStr = payload.replace("S", "").replace("I", "").replace("U", "")
            pesoStr = pesoStr.replace("ST", "").replace("US", "") // Estados: ST=Estável, US=Instável
            
            // Normalizar ponto decimal (algumas balanças usam vírgula)
            val normalized = pesoStr.replace(',', '.')
            
            // Extrair apenas números, ponto decimal e sinal
            // Formato PPDPPP (ex: "0784" = 0.784 kg ou "785" = 0.785 kg)
            var regex = Regex("[-+]?\\d+[.,]?\\d*")
            var match = regex.find(normalized)?.value
            
            // Tentar formato PPDPPP (4 dígitos onde os 3 últimos são decimais)
            if (match == null && payload.length == 4 && payload.all { it.isDigit() }) {
                val parteInteira = payload.substring(0, 1).toIntOrNull() ?: 0
                val parteDecimal = payload.substring(1).toIntOrNull() ?: 0
                val peso = parteInteira + parteDecimal / 1000.0
                Log.d("UsbHelper", "✅ Peso extraído (PPDPPP): $peso de payload '$payload'")
                return peso
            }
            
            // Tentar formato padrão com 3 decimais (ex: "0.785")
            if (match != null) {
                val cleanMatch = match.replace(',', '.')
                val peso = cleanMatch.toDoubleOrNull()
                if (peso != null) {
                    Log.d("UsbHelper", "✅ Peso extraído: $peso de payload '$payload'")
                    return peso
                }
            }
        }
        
        // Fallback: tentar extrair número diretamente (sem delimitadores)
        val regex = Regex("[-+]?\\d+[.,]\\d+")
        val match = regex.find(raw)?.value
        if (match != null) {
            val normalized = match.replace(',', '.')
            val peso = normalized.toDoubleOrNull()
            if (peso != null) {
                Log.d("UsbHelper", "✅ Peso extraído (fallback): $peso de '$raw'")
                return peso
            }
        }
        
        Log.d("UsbHelper", "❌ Não foi possível extrair peso de '$raw'")
        return null
    }
    
    /**
     * Verifica se o peso está estável (3 leituras consecutivas iguais)
     * Baseado na documentação: "Peso Variável: requer 3 leituras consecutivas estáveis"
     */
    fun verificarEstabilidade(leituras: MutableList<Double>, novaLeitura: Double): Boolean {
        leituras.add(novaLeitura)
        if (leituras.size > 3) leituras.removeAt(0)
        return leituras.size == 3 && leituras.distinct().size == 1
    }
    
    /**
     * Formatar peso para exibição no PDV
     */
    fun formatarPeso(peso: Double): String {
        return "%.3f kg".format(peso)
    }
}