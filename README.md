# Shuku

Gestor de arquivos comprimidos para Android: leve, rápido e com extras. Kotlin + Compose na interface, C++ (NDK) no motor.

## Estado
- v0.2: abrir ZIP, listar e extrair tudo (streaming, multithread, verificação CRC32, proteção zip-slip).
- ZIP64 e extração seletiva (toque nos itens dentro do arquivo) incluídos.
- 7z (LZMA, LZMA2, PPMd, BCJ) via LZMA SDK, e ícone do app.
- v0.7: interface estilo ZArchiver (barra com pesquisa, vistas Detalhado/Compacto/Grade, ordenação, folha inferior para arquivos, menu de seleção, Testar arquivos).
- Em falta: palavra-passe (ZIP e 7z), TAR/GZ/XZ/ZST.

## Roadmap
1. libarchive + zstd + xz: 7z, TAR, GZ, XZ, BZ2, ZST.
2. Criar arquivos, palavra-passe AES-256, ZIP64.
3. Extras: reparação de ZIP, comparação, duplicados, cofre cifrado, fila em segundo plano.

## Build
GitHub Actions gera o APK em cada push (artefacto `shuku-apk`).
Para APK assinado, define os Secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
