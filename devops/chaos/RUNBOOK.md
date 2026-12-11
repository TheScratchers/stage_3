# Runbook del laboratorio (paso a paso)

Documento interno del equipo: se borra del repositorio cuando terminen las ejecuciones.

## Cómo leer esto

| Marca | Significa |
|---|---|
| 🟦 **Git Bash** | Se escribe en Git Bash, **dentro de la carpeta `stage_3`**. Es casi todo. |
| 🟪 **PowerShell (admin)** | Solo en el paso 0.4 (cortafuegos y hora) y al final (7.3). |
| 👤 **PABLO / AIMAR / AMADO / LOS TRES** | Quién escribe el comando, en su ordenador. |
| 🎥 | Ese momento se graba para el vídeo. |

| Nodo | Ordenador de | IP | Qué tiene además |
|---|---|---|---|
| `n1` | **Pablo** | `10.22.146.112` | gateway, broker principal, Consul web, sonda y `verify.sh` |
| `n2` | **Aimar** | `10.22.146.113` | broker de reserva |
| `n3` | **Amado** | `10.22.146.114` | — |

**Reglas:**
1. Los comandos se copian y se pegan tal cual. En Git Bash se pega con **clic derecho → Paste** o con `Shift+Insert`.
2. Si cerráis un Git Bash, al abrir otro hay que repetir el paso **0.1** (los dos `export`), el `export D=...` y el último `export RUN=...`.
3. Cuando aparece `export RUN=...`, lo escriben **LOS TRES**, con el mismo nombre.
4. Pablo usa **tres** ventanas de Git Bash: la **V1** (comandos), la **V2** (sonda) y la **V3** (espejo de libros, abierta todo el día). V1 y V2 necesitan sus `export`.
5. No se tira el ordenador de Pablo (n1) salvo en T6 y T7, que son las que lo piden.

## Orden del día

Todo se hace hoy, desde cero, en este orden. Lo obligatorio va primero por si se acaba el tiempo.

| Bloque | Sección | Qué | Tiempo aprox. | Se graba |
|---|---|---|---|---|
| 1 | 0 | Preparación de los tres ordenadores y espejo de libros | 45 min | No |
| 2 | M5 | Benchmark A/B en 4 configuraciones (1, 2 y 3 nodos, y 3 nodos con 2 workers) | 90 min | No |
| 3 | 1–4 | Diseño A: arranque, carga, matriz y pruebas de fallos T1–T9 | 70 min | §1–3 y T1 |
| 4 | 5 | Diseño B: lo mismo (mínimo T1, T2, T3, T8 y T9) | 50 min | Arranque de B |
| 5 | M6 | Índice creciente (solo si queda tiempo) | 50 min | No |
| 6 | 6–7 | Subir los resultados a GitHub y recoger | 15 min | No |

**Si se acaba el tiempo, se quita en este orden:** el M6, luego T4–T7 del Diseño B, luego la
configuración `3nodes-2w` del M5. Nunca T1, T8 ni T9 de ningún diseño, ni `1node`, `2nodes` y `3nodes`
del M5.

Grabar no guarda nada: las medidas las guardan los scripts en `benchmarks/results/<RUN>/` cada vez que
se ejecutan. Todo lo que se ejecuta hoy acaba en GitHub en la sección 6.

---

## 0. Preparación (LOS TRES a la vez, unos 45 min, no se graba)

**0.1 Abrir Git Bash** 👤 LOS TRES. En el Explorador, abrid la carpeta `stage_3` y haced clic derecho en un hueco → *Mostrar más opciones* → **Open Git Bash here**. Después, en 🟦 Git Bash:

```bash
export NODO=n1          # Pablo n1, Aimar n2, Amado n3  ← CAMBIARLO
export DIA=20261211     # ← la fecha de hoy, la misma en los tres (AAAAMMDD)
ls                      # tienen que salir devops, services, samples...
```

**0.2 Código** 👤 LOS TRES, 🟦 Git Bash:

```bash
git checkout -- devops/deployment/cluster.env   # quita las IPs del otro día
git checkout main
git pull origin main
git log --oneline -1          # los tres tienen que ver el MISMO commit
```

**0.3 Programas** 👤 LOS TRES. Abrid **Docker Desktop** y esperad a que ponga *Engine running*. Después, en 🟦 Git Bash:

```bash
docker ps        # sale una tabla (aunque esté vacía), sin error
java -version    # 21
mvn -v           # 3.9.x
```

**0.4 Cortafuegos y hora** 👤 LOS TRES. Abrid **PowerShell como administrador**: menú Inicio → escribid `PowerShell` → clic derecho → *Ejecutar como administrador*. En 🟪 PowerShell, pegadlo todo junto:

```powershell
Remove-NetFirewallRule -DisplayName "TheScratchers*" -ErrorAction SilentlyContinue
New-NetFirewallRule -DisplayName "TheScratchers cluster" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 80,5701-5703,7001-7003,7011-7013,8000,8080,8300-8302,8500,61616
New-NetFirewallRule -DisplayName "TheScratchers cluster udp" -Direction Inbound -Action Allow -Protocol UDP -LocalPort 8301,8302
New-NetFirewallRule -DisplayName "TheScratchers ping" -Direction Inbound -Action Allow -Protocol ICMPv4 -IcmpType 8
w32tm /resync
w32tm /query /status
```

Si `w32tm /resync` da error, no pasa nada: lo que importa es la hora del paso 0.6. **Cerrad PowerShell** y volved a Git Bash.

**0.5 IPs y red** 👤 LOS TRES, 🟦 Git Bash:

```bash
sed -i -e 's/^N1_HOST=.*/N1_HOST=10.22.146.112/' -e 's/^N2_HOST=.*/N2_HOST=10.22.146.113/' -e 's/^N3_HOST=.*/N3_HOST=10.22.146.114/' devops/deployment/cluster.env
grep _HOST devops/deployment/cluster.env        # las 3 IPs
ping -n 2 10.22.146.112; ping -n 2 10.22.146.113; ping -n 2 10.22.146.114   # los tres responden
```

**0.6 Hora** 👤 LOS TRES a la vez (uno dice "ya"), 🟦 Git Bash: `date +%T`. La diferencia entre los tres tiene que ser de 2 segundos como mucho.

**0.7 Compilar** 👤 LOS TRES, 🟦 Git Bash (tarda varios minutos):

```bash
mvn clean verify                     # tiene que acabar en BUILD SUCCESS
./devops/builds/build-images.sh
```

Si `build-images` falla con `invalid file request ... .jar` (pasa por OneDrive), ejecutad esto y repetid `build-images`:

```bash
for f in $(find . -path '*/target/*.jar'); do cp "$f" "$f.tmp" && rm "$f" && mv "$f.tmp" "$f"; done
```

**0.8 Datos del ordenador** (para el informe) 👤 LOS TRES, 🟦 Git Bash:

```bash
mkdir -p benchmarks/results/hosts
{ hostname; echo "cpus: $NUMBER_OF_PROCESSORS"; systeminfo | grep -i -E "physical memory|memoria f"; docker --version; java -version 2>&1; } > benchmarks/results/hosts/host-$NODO.txt
```

**0.9 Servidor de ficheros** 👤 **AIMAR y AMADO**. Abrid una **segunda** ventana de Git Bash en `stage_3`, escribid esto y **dejadla abierta toda la sesión**. Sirve para que Pablo se lleve vuestros ficheros:

```bash
jwebserver -b 0.0.0.0 -p 8000 -d "$(pwd -W)/benchmarks/results"
```

**0.10 Espejo de libros** (para M5 y M6) 👤 **PABLO**. Abre la **V3** de Git Bash en `stage_3` y déjala
abierta toda la sesión. El primer comando descarga una vez los 300 libros del benchmark desde
gutenberg.org y comprueba cada uno con su checksum (unos minutos); el segundo los sirve en el puerto
8080, para que los crawlers de los tres nodos lean siempre el mismo texto y la red de fuera no cuente
en las medidas:

```bash
java -jar benchmarks/cluster/target/cluster-bench.jar mirror fetch --books samples/bench-books.txt --dir ~/bench-mirror
java -jar benchmarks/cluster/target/cluster-bench.jar mirror serve --dir ~/bench-mirror --port 8080
```

El `fetch` tiene que acabar sin errores. Desde n2 o n3 se comprueba con `curl -sI http://10.22.146.112:8080/ | head -1`: vale cualquier línea `HTTP/1.1 ...`; si no sale nada, el puerto está cerrado.

---

## M5. Benchmark A/B (antes de las pruebas de fallos, no se graba)

El mismo trabajo en el Diseño A y en el B, en cuatro configuraciones: la línea base y tres de escalado
(enunciado §4). Pablo lanza cada una en la **V1**; el script **escribe los comandos** `node-up` y
`monitor-up` que tiene que ejecutar cada uno en su ordenador, espera a que Pablo pulse **Enter**, mide, y
después escribe los `monitor-down` y `node-down` (con `REMOVE_DATA=1`). Cada diseño empieza con los
nodos vacíos: si algún libro ya estaba cargado, el script se para con `Already ingested`.

| Orden | Configuración | Comando 🟦 PABLO, V1 | Quién arranca nodos |
|---|---|---|---|
| M5.1 | Línea base, 1 nodo | `./benchmarks/cluster/run-pair.sh 1node 1` | Solo PABLO |
| M5.2 | 2 nodos | `./benchmarks/cluster/run-pair.sh 2nodes 1` | PABLO y AIMAR |
| M5.3 | 3 nodos | `./benchmarks/cluster/run-pair.sh 3nodes 1` | LOS TRES |
| M5.4 | 3 nodos, 2 workers cada uno (escalado por procesos) | `./benchmarks/cluster/run-pair.sh 3nodes-2w 1` | LOS TRES (dos `node-up` cada uno: worker 1 y 2) |

Cómo va cada configuración:

1. El script escribe `=== Design A, ..., run <id>` y debajo una línea por nodo. 👤 Cada uno copia **su**
   línea (`n1:` Pablo, `n2:` Aimar, `n3:` Amado) **sin** el prefijo `n1:` y la pega en su Git Bash. Lo
   mismo con la de `monitor-up`.
2. Cuando todos hayan terminado (última línea `Logs: ...`), PABLO pulsa **Enter**. El script mide solo
   (unos 10 minutos por diseño).
3. Al terminar, escribe los `monitor-down` y `node-down` de cada nodo: cada uno ejecuta los suyos y
   PABLO pulsa **Enter**. Luego se repite con el Diseño B.
4. Al acabar los dos diseños, el script escribe si las respuestas son iguales en A y B: tiene que decir
   **EQUIVALENT**.
5. 👤 PABLO, V1: se trae los recursos de n2 y n3, una vez por cada `run <id>` que escribió el script
   (uno de A y otro de B):

```bash
export RUN=<id que escribió el script>
for n in 2 3; do
  ip=10.22.146.11$((n+1))
  for f in resources-n$n.csv resources-summary-n$n.csv; do
    curl -fsS -o benchmarks/results/$RUN/$f http://$ip:8000/$RUN/$f 2>/dev/null || rm -f benchmarks/results/$RUN/$f
  done
done
ls benchmarks/results/$RUN
```

En `1node` no hay nada que traer; en `2nodes`, solo de n2.

Al acabar M5.4 los tres nodos quedan vacíos y parados, que es como empieza la sección 1.

---

---

## 1. Arrancar el Diseño A 🎥

👤 LOS TRES, 🟦 Git Bash: `export RUN=${DIA}_design-a_3nodes_r1`

| Orden | Quién | Comando 🟦 | Hay que esperar a... |
|---|---|---|---|
| 1 | PABLO | `./devops/deployment/node-up.sh a n1` | la última línea `Logs: docker logs ...` |
| 2 | AIMAR y AMADO (después de Pablo) | `./devops/deployment/node-up.sh a $NODO` | la última línea `Logs: ...` |
| 3 | PABLO | abrir en el navegador **http://10.22.146.112:8500** | que en *Services* salgan `crawler`, `indexer` y `search` con **3 instancias en verde** |

Si falta un nodo en Consul: en ese ordenador, `docker ps` (todos `Up`) y repetid el 0.4. Desde n1 se comprueba con `curl http://10.22.146.113:7001/health` (la IP del que falta).

## 2. Cargar los 20 libros por los 3 crawlers 🎥

👤 PABLO, V1, 🟦 Git Bash. Se reparten los libros entre los tres crawlers para que la matriz tenga ingesta en los 3 nodos:

```bash
grep -v -e '^#' -e '^$' samples/books.txt | tr -d '\r' > /tmp/libros.txt
sed -n '1,7p' /tmp/libros.txt > /tmp/libros-1; sed -n '8,14p' /tmp/libros.txt > /tmp/libros-2; sed -n '15,$p' /tmp/libros.txt > /tmp/libros-3
G=http://10.22.146.112/api
SEARCH_URL=$G CRAWLER_URL=http://10.22.146.112:7001 ./devops/deployment/load-corpus.sh /tmp/libros-1
SEARCH_URL=$G CRAWLER_URL=http://10.22.146.113:7001 ./devops/deployment/load-corpus.sh /tmp/libros-2
SEARCH_URL=$G CRAWLER_URL=http://10.22.146.114:7001 ./devops/deployment/load-corpus.sh /tmp/libros-3
curl -s $G/search/filters | grep -o '"total_books":[0-9]*'     # tiene que decir 20 (si no, esperad 10 s y repetidlo)
curl -s "$G/search?q=whale&limit=3"                            # una búsqueda de ejemplo para el vídeo
./devops/chaos/verify.sh before $RUN                           # tiene que acabar en INTACT
```

Las líneas `DIFFERS FROM CORPUS` son normales: Gutenberg ha cambiado el título del libro 84.

## 3. Matriz nodo × tarea 🎥

1. 👤 LOS TRES, 🟦: `./devops/evidence/collect-logs.sh $RUN $NODO`
2. 👤 PABLO, 🟦: se trae los ficheros (receta **R** de abajo) y después:

```bash
java devops/evidence/TaskMatrix.java benchmarks/results/$RUN
```

En la tabla, **cada nodo** tiene que tener `ingest`, `index` y `search`.

### R. Receta: recoger ficheros (al final de CADA prueba)

1. 👤 LOS TRES, 🟦: `./devops/evidence/collect-logs.sh $RUN $NODO`
2. 👤 Solo **el que provocó el fallo**, 🟦: `cp benchmarks/results/$RUN/chaos-events.csv benchmarks/results/$RUN/chaos-events-$NODO.csv`
3. 👤 PABLO, V1, 🟦, todo junto:

```bash
for n in 2 3; do
  ip=10.22.146.11$((n+1))
  for f in logs-n$n.log chaos-events-n$n.csv drain-n$n.txt join-n$n.txt; do
    curl -fsS -o benchmarks/results/$RUN/$f http://$ip:8000/$RUN/$f 2>/dev/null || rm -f benchmarks/results/$RUN/$f
  done
done
ls benchmarks/results/$RUN
```

4. 👤 PABLO: apuntad en `benchmarks/results/$RUN/notes.md` una línea con lo que pasó (cualquier cosa rara, errores, reintentos).

---

## 4. Pruebas, Diseño A

👤 LOS TRES (Pablo en V1 **y** V2), 🟦: `export D=a`. Los comandos de las pruebas usan `$D` para valer en los dos diseños.

Lo que pide el enunciado y en qué prueba está:

| Enunciado | Prueba |
|---|---|
| §5.1: un nodo, **con búsquedas y con ingesta/indexación en marcha** (en cada diseño) | **T1** (solo búsquedas, para el vídeo) y **T8** (en mitad de una carga) |
| §5.1: dos nodos a la vez (prueba límite) | **T9** |
| §3.3: una instancia nueva entra, una sale y una recuperada vuelve (en cada diseño) | **T2** (entra y sale) y **T3** (vuelve) |

### Plantilla: los mismos 8 pasos en cada prueba

En la tabla de abajo solo cambian el fallo (paso 4) y la recuperación (paso 6). La "F" es la fila de `documents/report/faults.md`.

| Paso | Quién | Dónde | Qué |
|---|---|---|---|
| 1 | LOS TRES | 🟦 (Pablo en V1 **y** V2) | `export RUN=${DIA}_design-${D}_3nodes_<nombre>_r1` (`<nombre>` = columna *Nombre*) |
| 2 | PABLO | V1 | `./devops/chaos/verify.sh before $RUN` → `INTACT` |
| 3 | PABLO | V2 | **Sonda**: `./devops/chaos/probe.sh search "http://10.22.146.112/api/search?q=whale" $RUN & sleep 2; tail -f benchmarks/results/$RUN/probe-search.csv` (van saliendo líneas con `200`) |
| 4 | el de la tabla | 🟦 | **fallo** |
| 5 | PABLO | V1 | esperar **60 s** y `./devops/chaos/verify.sh during $RUN` |
| 6 | el de la tabla | 🟦 | **recuperar** |
| 7 | PABLO | V2 | esperar **60 s**, `Ctrl+C` y después `kill %1` (saca el resumen de la sonda) |
| 8 | PABLO | V1 | `./devops/chaos/verify.sh after $RUN` → `INTACT`, y después la receta **R** |

**Sonda de rutas (T2, T3 y T4):** en el paso 3, en vez de `probe.sh`, usad `java devops/evidence/RouteProbe.java search "http://10.22.146.112/api/search?q=whale" $RUN`. Se para con `Ctrl+C` en el paso 7 y entonces no hace falta `kill %1`. Después de la receta R, en V1: `java devops/evidence/Propagation.java benchmarks/results/$RUN search`.

| Orden | F | Nombre | Quién | Fallo (paso 4) | Recuperar (paso 6) | Lo que tiene que pasar |
|---|---|---|---|---|---|---|
| T1 🎥 | F6 | `node` | AIMAR | `./devops/chaos/chaos.sh crash $D n2 node 1 $RUN` y después `docker ps -a` (todo `Exited`) | `./devops/chaos/chaos.sh recover $D n2 node 1 $RUN` | La sonda sigue en `200` y Consul pone n2 en rojo. `during`: libros `UNDER_REPLICATED`, ninguno `LOST`, y acaba en `NOT INTACT` (es lo normal). `after`: `INTACT` |
| T2 | — | `join` | AMADO | **Entra un worker nuevo** (solo búsqueda): `date +%s%3N \| tee benchmarks/results/$RUN/join-n3.txt; WORKER_ROLES=search ./devops/deployment/node-up.sh $D n3 2`. Esperad 30 s | **Sale**: `./devops/chaos/chaos.sh stop $D n3 worker 2 $RUN` | En Consul aparece una 4.ª instancia de `search` (`n3-w2`, puerto 7013) y en la sonda de rutas empieza a salir `10.22.146.114:7013`. Al pararla, deja de salir |
| T3 | F1 | `search` | AIMAR | `./devops/chaos/chaos.sh crash $D n2 worker 1 $RUN` | `./devops/chaos/chaos.sh recover $D n2 worker 1 $RUN` | El gateway deja de mandarle peticiones (como mucho, alguna petición fallida) y, al recuperarlo, vuelve a recibir tráfico |
| T4 | F2 | `freeze` | AMADO | `./devops/chaos/chaos.sh freeze $D n3 worker 1 $RUN` | `./devops/chaos/chaos.sh recover $D n3 worker 1 $RUN` | Alguna petición tarda hasta 10 s y luego va a otro nodo; Consul lo pone en rojo |
| T5 | F7 | `consul` | AMADO | `./devops/chaos/chaos.sh crash $D n3 consul 1 $RUN` | `./devops/chaos/chaos.sh recover $D n3 consul 1 $RUN` | La web de Consul sigue funcionando (quedan 2 de 3 servidores) y la búsqueda sigue respondiendo |
| T6 | F5 | `broker` | PABLO (en V1) | `./devops/chaos/chaos.sh crash $D n1 broker 1 $RUN` | `./devops/chaos/chaos.sh recover $D n1 broker 1 $RUN`. 30 s después, **AIMAR**: `./devops/chaos/drain.sh $D n2 n1 $RUN` | Los clientes pasan al broker de n2 y vuelven a n1. Aimar tiene `drain-n2.txt` (lo trae la receta R) |
| T7 | F8 | `gateway` | PABLO (en V1) | `./devops/chaos/chaos.sh crash $D n1 gateway 1 $RUN` | `./devops/chaos/chaos.sh recover $D n1 gateway 1 $RUN` | La sonda **falla** mientras el gateway está caído (es lo esperado) y vuelve a `200` al recuperarlo. `during` también falla |

**Al acabar T2**, AMADO quita el worker nuevo: `./devops/deployment/node-down.sh $D n3 2`.

**Antes de cada prueba:** si `verify.sh before` no da `INTACT` o `docker ps -a` muestra algo `Exited`, haced el **reinicio** (T8, paso 1) y volved a cargar (sección 2).

### T8: un nodo cae en mitad de una carga (F3 + F4 + F6 con ingesta)

Se tira n2 entero mientras se descargan e indexan libros. Así caen a la vez su crawler y su indexer (filas F3 y F4) y se cubre el §5.1 "con ingesta/indexación en marcha". Hace falta un clúster vacío:

1. **Reinicio** 👤 LOS TRES, 🟦: `REMOVE_DATA=1 ./devops/deployment/node-down.sh $D $NODO`. Después, `node-up` como en la sección 1, con `$D` (`./devops/deployment/node-up.sh $D n1` Pablo el primero, luego `./devops/deployment/node-up.sh $D $NODO`). En Consul, todo en verde.
2. 👤 LOS TRES (Pablo en V1 y V2): `export RUN=${DIA}_design-${D}_3nodes_node-during-load_r1`
3. 👤 PABLO, V2: la **sonda** del paso 3 de la plantilla (aquí no hay `verify.sh before`, porque el clúster está vacío).
4. 👤 PABLO, V1: `SEARCH_URL=http://10.22.146.112/api ./devops/deployment/load-corpus.sh 2>&1 | tee benchmarks/results/$RUN/load.txt`
5. 👤 AIMAR, cuando Pablo diga "ya" (cuando lleve unos 5 libros): `./devops/chaos/chaos.sh crash $D n2 node 1 $RUN`
6. 👤 PABLO, cuando la carga acabe (`Done: ...`), con n2 todavía caído: `./devops/chaos/verify.sh during $RUN`
7. 👤 AIMAR: `./devops/chaos/chaos.sh recover $D n2 node 1 $RUN`
8. 👤 PABLO: esperar 60 s; en V2, `Ctrl+C` y `kill %1`; en V1, `./devops/chaos/verify.sh after $RUN` → `INTACT` (ningún libro perdido). Después, la receta R.

Si la carga termina en `Only X of 20 books`, no se repite: es un resultado y se apunta en `notes.md`. Después de `recover`, repetid el mismo `load-corpus` para que entren los que faltan, y luego `verify.sh after`.

### T9: dos nodos a la vez (prueba límite, obligatoria)

La plantilla de 8 pasos con `<nombre>` = `two-nodes`. En el paso 4, **AIMAR y AMADO a la vez** ("3, 2, 1, ya"), cada uno en su ordenador:

```bash
./devops/chaos/chaos.sh crash $D $NODO node 1 $RUN
```

En el paso 6, los dos: `./devops/chaos/chaos.sh recover $D $NODO node 1 $RUN`. Antes de la receta R, los **dos** hacen el `cp` de `chaos-events` (paso 2 de R).

Es una prueba **límite**: con 3 nodos solo queda uno, así que se esperan fallos y no pasa nada. Se apunta lo que pase:
- **Diseño A:** libros `INACCESSIBLE` en `during`, Consul sin quórum (1 de 3) y quizá búsquedas que fallan. En `after` no tiene que haber ningún `LOST`.
- **Diseño B:** Hazelcast pierde las particiones que tenían su original y su copia en n2 y n3, así que la búsqueda puede devolver resultados incompletos incluso en `after`. Si pasa, es el resultado del límite y se explica en el informe.

Al terminar T9 no hace falta reiniciar: la siguiente sección empieza con `REMOVE_DATA`.

---

## 5. Diseño B

1. 👤 LOS TRES, 🟦: `REMOVE_DATA=1 ./devops/deployment/node-down.sh a $NODO`
2. 👤 LOS TRES (Pablo en V1 y V2): `export D=b` y `export RUN=${DIA}_design-b_3nodes_r1`
3. Sección 1 con **`b`**: `./devops/deployment/node-up.sh b n1` (Pablo el primero) y después `./devops/deployment/node-up.sh b $NODO`. 🎥 Consul con los 3 nodos.
4. Secciones 2 y 3 tal cual (las mismas órdenes).
5. Pruebas de la sección 4 con `D=b` (los comandos ya llevan `$D`). Mínimo, en este orden: **T1, T2, T3, T8 y T9**. Si hay tiempo, T4–T7. Al caer n2, Hazelcast tiene que mover sus particiones a los otros nodos sin perder datos (tiene una copia de reserva).

---

## M6. Índice creciente (solo si queda tiempo, no se graba)

Antes, 👤 LOS TRES: `REMOVE_DATA=1 ./devops/deployment/node-down.sh b $NODO` (los nodos tienen que
estar vacíos). Después, 👤 PABLO, V1:

```bash
./benchmarks/cluster/run-growing.sh 3nodes 1
```

Funciona como el M5, pero **cada tamaño del índice** (20, 100, 200 y 280 libros) empieza con los nodos
vacíos: el script escribe los `node-up` y `node-down` de cada tamaño y espera al **Enter** (8 veces en
total, 4 por diseño). Cada tamaño tiene que acabar en **EQUIVALENT**. Al terminar cada diseño, PABLO
se trae los recursos de n2 y n3 con el bucle del paso 5 del M5.

---

## 6. Guardar los resultados en GitHub (PABLO, al final)

Todo va a una rama nueva desde `main`. Los logs se añaden con `-f` porque el `.gitignore` excluye los
`*.log`: antes de añadirlos, abrid uno y comprobad que solo tiene la salida de los servicios.

🟦 Git Bash, V1:

```bash
git checkout -- devops/deployment/cluster.env        # las IPs no se suben
git checkout main
git pull origin main
git checkout -b test/lab-runs-$DIA
git add benchmarks/results
git add -f benchmarks/results/*/logs-*.log
git status --short | head -30                       # solo ficheros de benchmarks/results
git commit -m "test: lab runs of $DIA (M5, M6, P6)"
git push -u origin test/lab-runs-$DIA
```

Después, abrid la PR con el enlace que escribe el `push`.

## 7. Recoger

1. 👤 LOS TRES, 🟦: `./devops/deployment/node-down.sh b $NODO`
2. 👤 AIMAR y AMADO: en la ventana del `jwebserver`, `Ctrl+C`. 👤 PABLO: en la V3 (espejo), `Ctrl+C`.
3. 👤 LOS TRES, 🟪 PowerShell (admin): `Remove-NetFirewallRule -DisplayName "TheScratchers*"`

---

## 8. Guion del vídeo (4–7 min, máximo 10; YouTube oculto)

Título: `[Stage 3] Search Engine Project – TheScratchers (ULPGC)`. Mientras se graba: la sonda y Consul a la vez en la pantalla de Pablo, decid en voz alta el nombre del `RUN` y quitad las esperas al editar.

| Tiempo | Qué se ve | Sección | Habla |
|---|---|---|---|
| 0:00–2:00 | Los tres ordenadores, `node-up` y Consul con los servicios en 3 nodos (A y B) | 1 y 5 | Aimar |
| 2:00–4:30 | Carga por los 3 crawlers, búsquedas por el gateway, matriz nodo × tarea | 2 y 3 | Amado / Aimar |
| 4:30–6:30 | T1 (F6): sonda en marcha, n2 cae (`docker ps -a` en el de Aimar), Consul en rojo, búsquedas que siguen respondiendo, `during`, `recover`, `after` `INTACT` | 4, T1 | Pablo |
| 6:30–7:00 | Qué diseño recomendamos y por qué (con los números de M5) | — | Los tres |

---

## Si algo falla

| Problema | Qué hacer |
|---|---|
| `build-images`: `invalid file request ... .jar` | El bucle `for f in ...` del 0.7 y repetirlo |
| `node-up`: `Timed out waiting for ...` | `docker logs ts-a-$NODO-w1-worker-1 2>&1 \| tail -30` y enseñádselo a Aimar |
| Un nodo no sale en Consul | Ese nodo: `docker ps`. Desde n1: `curl http://<IP>:7001/health`. Si no responde, repetid el 0.4 en ese nodo |
| `load-corpus`: `Only X of 20 books` | Comprobad que Consul está todo en verde y repetid el mismo comando (los libros ya cargados salen `already_available`) |
| `verify.sh before` no da `INTACT` | **Reinicio** (T8, paso 1) y volved a cargar (sección 2) |
| M5/M6: `Already ingested, start from an empty cluster` | Algún nodo no estaba vacío: `REMOVE_DATA=1 ./devops/deployment/node-down.sh a $NODO` y lo mismo con `b`, y volved a lanzar esa configuración |
| M5/M6: se queda esperando instancias en Consul | Falta algún `node-up` o un nodo no sale en Consul: ver la fila "Un nodo no sale en Consul" |
| Los crawlers no descargan en M5/M6 | El espejo (V3 de Pablo) está cerrado, o falta el 8080 en el cortafuegos de n1: `curl -sI http://10.22.146.112:8080/` desde n2 tiene que responder |
| `chaos.sh`: `No container ...` | Lo estáis ejecutando en el ordenador equivocado, o con `a`/`b` cambiado |
| Se cerró un Git Bash | Repetid el 0.1 (`cd` a `stage_3` y los `export`), el `export D=...` y el `export RUN=...` de la prueba |
