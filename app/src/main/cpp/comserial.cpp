#include <jni.h>
#include <string>
#include <vector>
#include <iostream>
#include <fstream>
#include <unistd.h>
#include <fcntl.h>
#include <termios.h>
#include <sys/ioctl.h>
#include <errno.h>

// Variáveis globais para controle da porta COM
static int com_fd = -1;
static bool com_connected = false;

extern "C" {

/**
 * Conecta na porta COM
 */
JNIEXPORT jboolean JNICALL
Java_com_example_pdvserialscale_MainActivity_conectarPortaComJNI(JNIEnv *env, jobject thiz, jstring porta) {
    const char *porta_str = env->GetStringUTFChars(porta, 0);
    
    // Tentar abrir a porta informada
    com_fd = open(porta_str, O_RDWR | O_NOCTTY | O_NONBLOCK);
    
    // Se falhou e o nome parecia COMx, tentar /dev/ttySx
    if (com_fd == -1 && std::string(porta_str).rfind("COM", 0) == 0) {
        std::string idx = std::string(porta_str).substr(3);
        std::string linux_port = "/dev/ttyS" + idx;
        com_fd = open(linux_port.c_str(), O_RDWR | O_NOCTTY | O_NONBLOCK);
    }
    
    // Tentar famílias comuns no Android
    if (com_fd == -1) {
        std::vector<std::string> alternativas = {
            "/dev/ttyS0", "/dev/ttyS1", "/dev/ttyS2", "/dev/ttyS3", "/dev/ttyS4", "/dev/ttyS5", "/dev/ttyS6", "/dev/ttyS7",
            "/dev/ttyMT0", "/dev/ttyMT1", "/dev/ttyMT2", "/dev/ttyMT3",
            "/dev/ttyHS0", "/dev/ttyHS1", "/dev/ttyHS2", "/dev/ttyHS3",
            "/dev/ttyAMA0", "/dev/ttyAMA1",
            "/dev/ttyUSB0", "/dev/ttyUSB1", "/dev/ttyUSB2", "/dev/ttyUSB3"
        };
        for (const auto &p : alternativas) {
            com_fd = open(p.c_str(), O_RDWR | O_NOCTTY | O_NONBLOCK);
            if (com_fd != -1) break;
        }
    }
    
    // NÃO tentar /dev/ttyUSB - isso sempre funciona e dá falso positivo
    if (com_fd == -1) {
        env->ReleaseStringUTFChars(porta, porta_str);
        return JNI_FALSE;
    }
    
    // Configurar parâmetros da porta serial
    struct termios tty;
    if (tcgetattr(com_fd, &tty) != 0) {
        close(com_fd);
        com_fd = -1;
        env->ReleaseStringUTFChars(porta, porta_str);
        return JNI_FALSE;
    }
    
    // Tentar diferentes configurações de baud rate e paridade
    speed_t baud_rates[] = {B2400, B4800, B9600, B19200};
    bool configurado = false;
    
    for (int i = 0; i < 4; i++) {
        cfsetospeed(&tty, baud_rates[i]);
        cfsetispeed(&tty, baud_rates[i]);
        
    // Configuração: 7 bits, paridade PAR (Even), 1 stop bit (7E1)
    tty.c_cflag |= PARENB;   // Habilitar paridade
    tty.c_cflag &= ~PARODD;  // Paridade par
        tty.c_cflag &= ~CSTOPB;  // 1 stop bit
        tty.c_cflag &= ~CSIZE;   // Limpar bits de tamanho
        tty.c_cflag |= CS7;      // 7 bits de dados
        tty.c_cflag |= CREAD | CLOCAL; // Habilitar leitura e controle local
        
        // Configurar modo raw
        tty.c_lflag &= ~(ICANON | ECHO | ECHOE | ISIG);
        tty.c_iflag &= ~(IXON | IXOFF | IXANY);
        tty.c_oflag &= ~OPOST;
        
        // Configurar timeouts
        tty.c_cc[VTIME] = 0; // Sem timeout
        tty.c_cc[VMIN] = 0;  // Não bloquear
        
        // Aplicar configurações
        if (tcsetattr(com_fd, TCSANOW, &tty) == 0) {
            configurado = true;
            break;
        }
    }
    
    if (!configurado) {
        close(com_fd);
        com_fd = -1;
        env->ReleaseStringUTFChars(porta, porta_str);
        return JNI_FALSE;
    }
    
    com_connected = true;
    env->ReleaseStringUTFChars(porta, porta_str);
    return JNI_TRUE;
}

/**
 * Lê dados da porta COM
 */
JNIEXPORT jbyteArray JNICALL
Java_com_example_pdvserialscale_MainActivity_lerDadosComJNI(JNIEnv *env, jobject thiz) {
    if (!com_connected || com_fd == -1) {
        return env->NewByteArray(0);
    }
    
    char buffer[512];
    int bytes_read = read(com_fd, buffer, sizeof(buffer));
    
    if (bytes_read > 0) {
        // Limpar buffer de caracteres de controle
        for (int i = 0; i < bytes_read; i++) {
            if (buffer[i] < 0x20 && buffer[i] != 0x0A && buffer[i] != 0x0D) {
                buffer[i] = 0x20; // Substituir por espaço
            }
        }
        
        jbyteArray result = env->NewByteArray(bytes_read);
        env->SetByteArrayRegion(result, 0, bytes_read, (jbyte*)buffer);
        return result;
    }
    
    return env->NewByteArray(0);
}

/**
 * Escreve dados na porta COM
 */
JNIEXPORT jboolean JNICALL
Java_com_example_pdvserialscale_MainActivity_escreverDadosComJNI(JNIEnv *env, jobject thiz, jbyteArray dados) {
    if (!com_connected || com_fd == -1) {
        return JNI_FALSE;
    }
    
    jsize len = env->GetArrayLength(dados);
    jbyte* bytes = env->GetByteArrayElements(dados, 0);
    
    int bytes_written = write(com_fd, bytes, len);
    
    env->ReleaseByteArrayElements(dados, bytes, 0);
    
    return (bytes_written == len) ? JNI_TRUE : JNI_FALSE;
}

/**
 * Desconecta da porta COM
 */
JNIEXPORT void JNICALL
Java_com_example_pdvserialscale_MainActivity_desconectarPortaComJNI(JNIEnv *env, jobject thiz) {
    if (com_fd != -1) {
        close(com_fd);
        com_fd = -1;
    }
    com_connected = false;
}

/**
 * Verifica se a porta COM está disponível
 */
JNIEXPORT jboolean JNICALL
Java_com_example_pdvserialscale_MainActivity_verificarPortaComJNI(JNIEnv *env, jobject thiz, jstring porta) {
    const char *porta_str = env->GetStringUTFChars(porta, 0);
    
    // Tentar abrir a porta específica para verificar se está disponível
    int test_fd = open(porta_str, O_RDWR | O_NOCTTY | O_NONBLOCK);
    
    if (test_fd == -1 && std::string(porta_str).rfind("COM", 0) == 0) {
        std::string idx = std::string(porta_str).substr(3);
        std::string linux_port = "/dev/ttyS" + idx;
        test_fd = open(linux_port.c_str(), O_RDWR | O_NOCTTY | O_NONBLOCK);
    }
    
    // NÃO tentar /dev/ttyUSB - isso sempre funciona
    bool available = (test_fd != -1);
    
    if (test_fd != -1) {
        close(test_fd);
    }
    
    env->ReleaseStringUTFChars(porta, porta_str);
    return available ? JNI_TRUE : JNI_FALSE;
}

/**
 * Lista portas COM disponíveis
 */
JNIEXPORT jobjectArray JNICALL
Java_com_example_pdvserialscale_MainActivity_listarPortasComJNI(JNIEnv *env, jobject thiz) {
    std::vector<std::string> portas;
    
    // Tentar portas COM padrão
    for (int i = 1; i <= 8; i++) {
        std::string porta = "COM" + std::to_string(i);
        if (access(porta.c_str(), F_OK) == 0) {
            portas.push_back(porta);
        }
    }
    
    // Tentar portas Linux clássicas
    for (int i = 0; i < 8; i++) {
        std::string porta = "/dev/ttyS" + std::to_string(i);
        if (access(porta.c_str(), F_OK) == 0) {
            portas.push_back(porta);
        }
    }
    // Tentar famílias comuns no Android
    for (int i = 0; i < 4; i++) {
        std::string porta = "/dev/ttyMT" + std::to_string(i);
        if (access(porta.c_str(), F_OK) == 0) portas.push_back(porta);
    }
    for (int i = 0; i < 4; i++) {
        std::string porta = "/dev/ttyHS" + std::to_string(i);
        if (access(porta.c_str(), F_OK) == 0) portas.push_back(porta);
    }
    for (int i = 0; i < 2; i++) {
        std::string porta = "/dev/ttyAMA" + std::to_string(i);
        if (access(porta.c_str(), F_OK) == 0) portas.push_back(porta);
    }
    // Tentar portas USB-Serial
    for (int i = 0; i < 4; i++) {
        std::string porta = "/dev/ttyUSB" + std::to_string(i);
        if (access(porta.c_str(), F_OK) == 0) {
            portas.push_back(porta);
        }
    }
    
    // Criar array Java
    jobjectArray result = env->NewObjectArray(portas.size(), env->FindClass("java/lang/String"), nullptr);
    
    for (size_t i = 0; i < portas.size(); i++) {
        jstring str = env->NewStringUTF(portas[i].c_str());
        env->SetObjectArrayElement(result, i, str);
        env->DeleteLocalRef(str);
    }
    
    return result;
}

} // extern "C"
