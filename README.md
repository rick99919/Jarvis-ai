# Jarvis — aplicativo Android

App do Jarvis com cérebro dourado animado e widget nativo para a tela inicial.
Tema preto, verde esmeralda e dourado.

## Passo a passo (só com o celular)

### 1. Criar a conta e o repositório no GitHub
1. Abra **github.com** no navegador do celular e crie uma conta grátis.
2. Toque em **+** (canto superior) → **New repository**.
3. Nome: `jarvis-android`. Deixe **Public** ou **Private**. Toque em **Create repository**.

### 2. Subir os arquivos
1. Descompacte o arquivo `jarvis-android.zip` no celular.
2. No repositório, toque em **Add file → Upload files**.
3. Selecione **todos** os arquivos e pastas do projeto e confirme o envio (Commit changes).
   - Atenção: a pasta `.github` precisa ir junto, é ela que compila o APK.

### 3. Compilar o APK
1. No repositório, toque na aba **Actions**.
2. O workflow **Build APK do Jarvis** roda sozinho após o envio (ou toque em **Run workflow**).
3. Espere ficar verde (uns 3–5 minutos).

### 4. Baixar e instalar
1. Toque na execução verde → desça até **Artifacts** → baixe **jarvis-apk**.
2. Descompacte e toque em `app-debug.apk` para instalar.
3. Se o celular pedir, permita **instalar apps de fontes desconhecidas** para o navegador/arquivos.

### 5. Adicionar o widget
1. Aperte e segure um espaço vazio da tela inicial → **Widgets**.
2. Procure **Jarvis** e arraste para a tela.
3. Toque no widget abre o aplicativo. Ele atualiza sozinho a cada 15–30 minutos.

## Conectar aos dados reais
Hoje o cérebro, a memória e a evolução do Jarvis rodam no servidor, que ainda não tem
endereço público. Por isso o app mostra **"Sem conexão"** sem inventar números.

Quando existir uma URL pública, edite `app/src/main/java/com/ricardo/jarvis/Config.kt`
e coloque o endereço em `STATE_URL`. O servidor deve devolver JSON assim:

```json
{"life":42,"balance":0.0,"evolution":16.3,"learning":16.5,"state":"Trabalhando","goal":100}
```

Depois é só subir a alteração no GitHub que um novo APK é compilado.

## Limitações honestas
- É um APK **debug** (para uso pessoal), não está na Play Store.
- O widget mostra uma imagem do cérebro (o Android não anima widget); a animação
  com impulsos em tempo real acontece dentro do aplicativo.
- Sem URL pública do servidor, os números não aparecem — nada é fingido.
