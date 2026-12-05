# Shuku

Gestor de arquivos comprimidos para Android: leve, rápido e com extras. Kotlin + Compose na interface, C++ (NDK) no motor.

## Estado
- v0.1: abrir um ZIP e listar o conteúdo (lê só o diretório central, sem carregar o ficheiro todo).

## Roadmap
1. Extração de ZIP em streaming (zlib) com multithread.
2. libarchive + zstd + xz: 7z, TAR, GZ, XZ, BZ2, ZST.
3. Criar arquivos, palavra-passe AES-256, ZIP64.
4. Extras: reparação de ZIP, comparação, duplicados, cofre cifrado, fila em segundo plano.

## Build
GitHub Actions gera o APK em cada push (artefacto `shuku-apk`).
Para APK assinado, define os Secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
