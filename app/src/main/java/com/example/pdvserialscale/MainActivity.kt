package com.example.pdvserialscale

import android.app.PendingIntent
import android.content.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.os.Build
import android.util.Log
import android.widget.Button
import android.widget.TextView
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.*
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var usbManager: UsbManager
    private var serialPort: UsbSerialPort? = null
    private lateinit var txtPeso: TextView
    private lateinit var txtStatus: TextView
    private lateinit var txtLog: TextView
    private lateinit var btnConectar: Button
    private lateinit var btnDesconectar: Button
    private lateinit var btnConectarCom: Button
    private lateinit var scrollView: ScrollView
    
    private val leituras = mutableListOf<Double>()
    private val ACTION_USB_PERMISSION = "com.example.pdvserialscale.USB_PERMISSION"
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var readingJob: Job? = null
    
    // ===== COM Direto (JNI) =====
    private var comJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        
        // Inicializar views
        txtPeso = findViewById(R.id.txtPeso)
        txtStatus = findViewById(R.id.txtStatus)
        txtLog = findViewById(R.id.txtLog)
        btnConectar = findViewById(R.id.btnConectar)
        btnDesconectar = findViewById(R.id.btnDesconectar)
        btnConectarCom = findViewById(R.id.btnConectarCom)
        scrollView = findViewById<ScrollView>(R.id.scrollView)
        
        // Configurar botões
        btnConectar.setOnClickListener { conectarDispositivo() }
        btnDesconectar.setOnClickListener { desconectarDispositivo() }
        btnConectarCom.setOnClickListener { conectarComAuto() }
        
        // Inicializar USB Manager
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        
        // Registrar receivers
        registerUsbReceivers()
        
        // Log inicial
        logLine("=== PDV Serial Scale v1.0 ===")
        logLine("Integração RS-232 para PDV Android")
        
        // Verificar USB Host
        val supportsUsbHost = packageManager.hasSystemFeature("android.hardware.usb.host")
        if (supportsUsbHost) {
            logLine("USB Host: Suportado")
            setStatus("Pronto - Clique em Conectar")
            procurarDispositivos()
        } else {
            logLine("ERRO: USB Host não suportado")
            setStatus("ERRO: Dispositivo não suporta USB Host")
        }
    }

    override fun onResume() {
        super.onResume()
        registerUsbReceivers()
    }

    override fun onPause() {
        super.onPause()
        unregisterUsbReceivers()
    }

    override fun onDestroy() {
        super.onDestroy()
        desconectarDispositivo()
        ioScope.cancel()
        desconectarCom()
    }

    private fun registerUsbReceivers() {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        registerReceiver(usbReceiver, filter)
    }

    private fun unregisterUsbReceivers() {
        try {
            unregisterReceiver(usbReceiver)
        } catch (e: Exception) {
            Log.e("MainActivity", "Erro ao desregistrar receiver: ${e.message}")
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_USB_PERMISSION -> {
                    val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
                    if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                        logLine("✅ Permissão USB concedida")
                        abrirPortaSerial()
                    } else {
                        setStatus("Permissão USB negada")
                        logLine("❌ Permissão USB negada")
                        
                        // Mostrar diálogo para orientar o usuário
                        runOnUiThread {
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Permissão USB Necessária")
                                .setMessage("Para usar a balança, é preciso habilitar as permissões USB manualmente.\n\n" +
                                        "Passos:\n" +
                                        "1. Vá em Configurações > Apps\n" +
                                        "2. Encontre 'Balança Digital'\n" +
                                        "3. Toque em 'Permissões'\n" +
                                        "4. Ative todas as permissões USB\n" +
                                        "5. Volte ao app e clique 'Conectar'\n\n" +
                                        "Ou desconecte e reconecte o cabo da balança.")
                                .setPositiveButton("Abrir Configurações") { dialog, _ ->
                                    dialog.dismiss()
                                    // Tentar abrir as configurações do app
                                    try {
                                        val intent = Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                                        intent.data = android.net.Uri.parse("package:$packageName")
                                        startActivity(intent)
                                        logLine("Configurações abertas - habilite as permissões USB")
                                    } catch (e: Exception) {
                                        logLine("Erro ao abrir configurações: ${e.message}")
                                        setStatus("Abra manualmente: Configurações > Apps > Balança Digital > Permissões")
                                    }
                                }
                                .setNegativeButton("Cancelar") { dialog, _ ->
                                    dialog.dismiss()
                                }
                                .setCancelable(false)
                                .show()
                        }
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    logLine("Dispositivo USB conectado")
                    procurarDispositivos()
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    logLine("Dispositivo USB desconectado")
                    desconectarDispositivo()
                }
            }
        }
    }

    private fun procurarDispositivos() {
        try {
            // Primeiro, verificar se há dispositivos USB conectados
            val deviceList = usbManager.deviceList
            if (deviceList.isEmpty()) {
                logLine("❌ Nenhum dispositivo USB conectado")
                logLine("Conecte o cabo da balança no USB")
                setStatus("Nenhum dispositivo USB conectado")
                return
            }
            
            logLine("✅ ${deviceList.size} dispositivo(s) USB conectado(s)")
            
            // Procurar por drivers USB-Serial específicos
            val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
            
            if (drivers.isEmpty()) {
                logLine("❌ Nenhum driver USB-Serial encontrado")
                logLine("Dispositivos conectados:")
                deviceList.values.forEach { device ->
                    logLine("- ${device.deviceName} (VID: ${device.vendorId})")
                }
                logLine("Verifique se o cabo da balança está conectado")
                setStatus("Nenhum driver USB-Serial encontrado")
                return
            }
            
            val driver = drivers[0]
            val device = driver.device
            logLine("✅ Driver USB-Serial encontrado: ${device.deviceName}")
            logLine("Vendor ID: ${device.vendorId}")
            setStatus("Driver USB-Serial encontrado - Clique em Conectar")
            
        } catch (e: Exception) {
            logLine("Erro ao procurar dispositivos: ${e.message}")
            setStatus("Erro na busca")
        }
    }

    private fun conectarDispositivo() {
        try {
            if (serialPort?.isOpen == true) {
                logLine("Já conectado")
                return
            }
            
            logLine("Procurando dispositivos USB...")
            setStatus("Procurando dispositivos USB...")
            
            // Listar todos os dispositivos USB primeiro
            val deviceList = usbManager.deviceList
            logLine("Total de dispositivos USB: ${deviceList.size}")
            deviceList.values.forEach { device ->
                logLine("- ${device.deviceName} (VID: ${device.vendorId})")
            }
            
            val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
            if (drivers.isEmpty()) {
                logLine("❌ Nenhum driver USB-Serial encontrado")
                logLine("Verifique se o cabo da balança está conectado")
                setStatus("Nenhum driver USB-Serial encontrado")
                return
            }
            
            // Filtrar para ignorar a impressora padrão
            var driver: UsbSerialDriver? = null
            for (d in drivers) {
                val device = d.device
                // Ignorar a porta padrão da impressora
                if (device.deviceName.indexOf("/dev/bus/usb/001/003") != -1) {
                    logLine("Ignorando impressora padrão: ${device.deviceName}")
                    continue
                }
                
                driver = d
                break
            }
            
            if (driver == null) {
                logLine("❌ Nenhum dispositivo USB-Serial válido encontrado")
                logLine("Tente desconectar a impressora ou conectar o cabo da balança")
                setStatus("Nenhum dispositivo válido encontrado")
                return
            }
            
            val selectedDevice: UsbDevice = driver!!.device
            logLine("✅ Usando dispositivo: ${selectedDevice.deviceName}")
            
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) 
                PendingIntent.FLAG_IMMUTABLE else 0
            val permissionIntent = PendingIntent.getBroadcast(
                this, 0, Intent(ACTION_USB_PERMISSION), flags
            )
            
            logLine("Solicitando permissão USB...")
            logLine("Verificando se já tem permissão...")
            
            // Verificar se já tem permissão
            if (usbManager.hasPermission(selectedDevice)) {
                logLine("✅ Já tem permissão - conectando diretamente")
                abrirPortaSerial()
            } else {
                logLine("❌ Não tem permissão - solicitando...")
                setStatus("Solicitando permissão USB...")
                usbManager.requestPermission(selectedDevice, permissionIntent)
                logLine("Permissão solicitada - aguardando resposta do usuário")
            }
            
        } catch (e: Exception) {
            logLine("Erro ao conectar: ${e.message}")
            setStatus("Erro na conexão")
        }
    }

    private fun abrirPortaSerial() {
        try {
            val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(usbManager)
            if (drivers.isEmpty()) return
            
            // Filtrar para ignorar a impressora padrão
            var driver: UsbSerialDriver? = null
            for (d in drivers) {
                val device = d.device
                // Ignorar a porta padrão da impressora
                if (device.deviceName.indexOf("/dev/bus/usb/001/003") != -1) {
                    logLine("Ignorando impressora padrão: ${device.deviceName}")
                    continue
                }
                
                driver = d
                break
            }
            
            if (driver == null) {
                logLine("❌ Nenhum driver USB-Serial válido encontrado")
                return
            }
            
            val connection = usbManager.openDevice(driver.device)
            
            if (connection == null) {
                logLine("Erro: Não foi possível abrir conexão USB")
                return
            }
            
            serialPort = driver.ports[0]
            serialPort?.open(connection)
            
            // IMPORTANTE: Algumas balanças Toledo NÃO gostam de DTR/RTS ativos
            // Desabilitar DTR/RTS para comunicação passiva
            logLine("Desabilitando DTR/RTS (comunicação passiva)...")
            serialPort?.dtr = false
            serialPort?.rts = false
            
            // PRT3: Configurar para 8N1 (8 bits, no parity, 1 stop bit)
            logLine("Configurando PRT3: 2400 baud, 8N1...")
            serialPort?.setParameters(
                2400,
                UsbSerialPort.DATABITS_8,
                UsbSerialPort.STOPBITS_1,
                UsbSerialPort.PARITY_NONE
            )
            
            logLine("Porta serial aberta: 2400/8N1 (PRT3)")
            logLine("Enviando ENQ (0x05) periodicamente...")
            setStatus("Conectado - Protocolo PRT3")
            
            iniciarLeituraSerial()
            
        } catch (e: Exception) {
            logLine("Erro ao abrir porta serial: ${e.message}")
            setStatus("Erro na abertura da porta")
        }
    }

    private fun iniciarLeituraSerial() {
        readingJob?.cancel()
        readingJob = ioScope.launch {
            val buffer = ByteArray(256)
            logLine("Iniciando leitura serial...")
            
            // Fazer flush do buffer inicial
            try {
                delay(100)
                val flushBuffer = ByteArray(256)
                while (serialPort?.read(flushBuffer, 100) ?: 0 > 0) {
                    logLine("Limpeza de buffer antigo...")
                }
            } catch (e: Exception) {
                logLine("Erro ao limpar buffer: ${e.message}")
            }
            
            // Protocolo PRT3: Enviar ENQ (0x05) para solicitar peso
            logLine("Configurado para PRT3 (ENQ/STX/ETX)")
            logLine("Aguardando leitura...")
            
            // Protocolo PRT3: Enviar ENQ (0x05) periodicamente e processar [STX][PPPPP][ETX]
            var ultimoEnq = System.currentTimeMillis()
            val intervalEnq = 1000L // Enviar ENQ a cada 1 segundo
            
            while (isActive) {
                try {
                    val port = serialPort ?: break
                    
                    // Enviar ENQ a cada segundo
                    val agora = System.currentTimeMillis()
                    if (agora - ultimoEnq >= intervalEnq) {
                        try {
                            port.write(byteArrayOf(0x05), 500) // ENQ
                            ultimoEnq = agora
                        } catch (e: Exception) {
                            logLine("Erro ao enviar ENQ: ${e.message}")
                        }
                    }
                    
                    val numBytes = port.read(buffer, 500) // Timeout menor para responder mais rápido
                    
                    if (numBytes > 0) {
                        val data = buffer.copyOf(numBytes)
                        
                        // Log IMEDIATO de QUALQUER dado recebido
                        logLine("")
                        logLine("═══════════════════════════════════════")
                        logLine("📥 DADOS BRUTOS RECEBIDOS: ${numBytes} bytes")
                        logLine("═══════════════════════════════════════")
                        logLine("")
                        
                        // Mostrar em HEX
                        val hexStr = data.joinToString(" ") { "%02X".format(it) }
                        logLine("HEX: $hexStr")
                        logLine("")
                        
                        // Mostrar em ASCII
                        val asciiStr = String(data)
                        logLine("ASCII: '$asciiStr'")
                        logLine("")
                        
                        // Mostrar cada byte individualmente
                        logLine("BYTE A BYTE:")
                        for ((index, byte) in data.withIndex()) {
                            val char = if (byte in 32..126) byte.toChar() else '.'
                            logLine("  [$index] 0x%02X = %3d = '%c'".format(byte, byte, char))
                        }
                        logLine("")
                        logLine("═══════════════════════════════════════")
                        
                        // Tentar parsing
                        val peso = UsbHelper.parsePeso(data)
                        if (peso != null) {
                            logLine("   ✅ Peso detectado: $peso kg")
                            withContext(Dispatchers.Main) {
                                atualizarUI(peso)
                            }
                        } else {
                            logLine("   ❌ Parsing falhou - MAS DADOS CHEGARAM!")
                            // Mesmo sem parsing, atualizar UI com dados brutos
                            withContext(Dispatchers.Main) {
                                setStatus("DADOS: $asciiStr")
                            }
                        }
                        logLine("═══════════════════════════════════════")
                        logLine("")
                    }
                } catch (e: IOException) {
                    logLine("Erro na leitura: ${e.message}")
                    break
                } catch (e: Exception) {
                    logLine("Erro inesperado: ${e.message}")
                }
            }
        }
    }

    private fun atualizarUI(peso: Double) {
        try {
            if (UsbHelper.verificarEstabilidade(leituras, peso)) {
                txtPeso.text = UsbHelper.formatarPeso(peso)
                setStatus("Peso estável: ${UsbHelper.formatarPeso(peso)}")
                logLine("Peso estável: ${UsbHelper.formatarPeso(peso)}")
            } else {
                txtPeso.text = "Instável"
                setStatus("Peso instável - aguardando estabilização")
            }
        } catch (e: Exception) {
            logLine("Erro ao atualizar UI: ${e.message}")
        }
    }

    private fun desconectarDispositivo() {
        try {
            readingJob?.cancel()
            readingJob = null
            
            // Desconectar modo USB
            serialPort?.close()
            serialPort = null
            
            // Encerrar COM direto
            desconectarCom()
            
            setStatus("Desconectado")
            txtPeso.text = "0.000 kg"
            logLine("Dispositivo desconectado")
            
        } catch (e: Exception) {
            logLine("Erro ao desconectar: ${e.message}")
        }
    }

    // ===== COM Direto (JNI) =====
    private fun conectarComAuto() {
        try {
            setStatus("Detectando porta COM...")
            logLine("Iniciando varredura de portas COM...")

            val candidatos = mutableListOf<String>()

            // 1) PORTAS MAIS PROVÁVEIS PRIMEIRO (prioridade)
            candidatos.add("/dev/ttyS7")
            candidatos.add("/dev/ttyS1")
            candidatos.add("/dev/ttyS0")

            // 2) Tentar via JNI lista (se disponível)
            try {
                val jniPorts = listarPortasComJNI()
                candidatos.addAll(jniPorts)
            } catch (_: Throwable) { }

            // 3) Acrescentar outras portas comuns de Android (sem duplicar as já testadas)
            val extras = mutableListOf<String>()
            (0..7).forEach { 
                val porta = "/dev/ttyS$it"
                if (!candidatos.contains(porta)) {
                    extras.add(porta)
                }
            }
            (0..3).forEach { extras.add("/dev/ttyMT$it") }
            (0..3).forEach { extras.add("/dev/ttyHS$it") }
            (0..1).forEach { extras.add("/dev/ttyAMA$it") }
            (0..3).forEach { extras.add("/dev/ttyUSB$it") }
            candidatos.addAll(extras)

            // Remover duplicados preservando ordem
            val vistos = HashSet<String>()
            val listaFinal = candidatos.filter { vistos.add(it) }

            var conectou = false
            for (porta in listaFinal) {
                logLine("Testando porta: $porta")
                try {
                    if (conectarPortaComJNI(porta)) {
                        setStatus("COM conectado: $porta")
                        logLine("✅ COM conectado: $porta")
                        conectou = true
                        comJob?.cancel()
                        comJob = ioScope.launch { iniciarLeituraCom() }
                        break
                    }
                } catch (_: Throwable) { }
            }

            if (!conectou) {
                setStatus("Nenhuma porta COM válida encontrada")
                logLine("❌ Não foi possível abrir nenhuma COM entre os candidatos")
            }
        } catch (e: Exception) {
            logLine("Erro COM: ${e.message}")
            setStatus("Erro COM")
        }
    }

    private suspend fun iniciarLeituraCom() {
        withContext(Dispatchers.IO) {
            try {
                val bufferMax = 256
                logLine("Iniciando leitura COM...")
                // PRT3: enviar ENQ (0x05) periodicamente para solicitar peso
                var ultimoEnq = System.currentTimeMillis()
                val intervalEnq = 1000L
                var ciclosSemDados = 0
                while (isActive) {
                    // Enviar ENQ a cada segundo para estimular resposta
                    val agora = System.currentTimeMillis()
                    if (agora - ultimoEnq >= intervalEnq) {
                        try {
                            val ok = escreverDadosComJNI(byteArrayOf(0x05))
                            if (!ok) {
                                logLine("Aviso: envio ENQ (COM) falhou")
                            }
                        } catch (e: Throwable) {
                            logLine("Erro ao enviar ENQ (COM): ${e.message}")
                        } finally {
                            ultimoEnq = agora
                        }
                    }
                    val data = lerDadosComJNI()
                    if (data != null && data.isNotEmpty()) {
                        logLine("")
                        logLine("═══════════════════════════════════════")
                        logLine("📥 COM DADOS: ${data.size} bytes")
                        logLine("═══════════════════════════════════════")
                        val hexStr = data.joinToString(" ") { "%02X".format(it) }
                        logLine("HEX: $hexStr")
                        val asciiStr = String(data)
                        logLine("ASCII: '$asciiStr'")

                        val peso = UsbHelper.parsePeso(data)
                        if (peso != null) {
                            logLine("   ✅ Peso detectado (COM): $peso kg")
                            withContext(Dispatchers.Main) { atualizarUI(peso) }
                        } else {
                            logLine("   ❌ Parsing falhou (COM) - dados chegaram")
                            withContext(Dispatchers.Main) { setStatus("COM DADOS: $asciiStr") }
                        }
                        logLine("═══════════════════════════════════════")
                        ciclosSemDados = 0
                    } else {
                        ciclosSemDados++
                        if (ciclosSemDados % 50 == 0) { // ~1s com delay(20)
                            logLine("(COM) Ainda aguardando dados... enviando ENQ periódico")
                        }
                        delay(20)
                    }
                }
            } catch (e: Exception) {
                logLine("Erro leitura COM: ${e.message}")
            } finally {
                desconectarCom()
            }
        }
    }

    private fun desconectarCom() {
        try {
            comJob?.cancel()
            comJob = null
            desconectarPortaComJNI()
            logLine("COM desconectado")
        } catch (e: Exception) {
            logLine("Erro ao desconectar COM: ${e.message}")
        }
    }

    companion object {
        init {
            try {
                System.loadLibrary("comserial")
            } catch (e: Throwable) {
                // Log silencioso para evitar crash se a lib não carregar em dispositivos sem suporte
                android.util.Log.e("MainActivity", "Falha ao carregar lib comserial: ${e.message}")
            }
        }
    }

    // Declarações JNI
    external fun conectarPortaComJNI(porta: String): Boolean
    external fun lerDadosComJNI(): ByteArray
    external fun escreverDadosComJNI(dados: ByteArray): Boolean
    external fun desconectarPortaComJNI()
    external fun verificarPortaComJNI(porta: String): Boolean
    external fun listarPortasComJNI(): Array<String>

    // TCP cliente removido para build simplificado apenas USB

    private fun setStatus(text: String) {
        txtStatus.text = "Status: $text"
        Log.d("MainActivity", "Status: $text")
    }

    private fun logLine(msg: String) {
        try {
            val timestamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
            runOnUiThread {
                // Adicionar nova linha
                txtLog.append("[$timestamp] $msg\n")
                
                // Limitar número de linhas (manter apenas últimas 50 linhas)
                val lines = txtLog.text.toString().lines()
                if (lines.size > 50) {
                    val newText = lines.takeLast(50).joinToString("\n")
                    txtLog.text = newText
                }
                
                // Scroll automático para o final
                scrollView.post {
                    scrollView.fullScroll(ScrollView.FOCUS_DOWN)
                }
            }
            Log.d("MainActivity", msg)
        } catch (e: Exception) {
            Log.e("MainActivity", "Erro no log: ${e.message}")
        }
    }
    
    // ===== APENAS USB - MÉTODOS COM/TCP REMOVIDOS =====
}
