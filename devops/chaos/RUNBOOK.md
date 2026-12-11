# Runbook del laboratorio (paso a paso)

Documento interno del equipo: se borra del repositorio cuando terminen las ejecuciones.

## Cómo leer esto

| Marca | Significa |
|---|---|
| 🟦 **Git Bash** | Se escribe en Git Bash, **dentro de la carpeta `stage_3`**. Es casi todo. |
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
3. Cuando aparece `export RUN=...`, lo escriben **LOS TRES**, con el mismo nombre, y Pablo **en sus dos ventanas** (V1 y V2).
4. Pablo usa **dos** ventanas de Git Bash: la **V1** (comandos) y la **V2** (sonda). Las dos necesitan sus `export`.
5. No se tira el ordenador de Pablo (n1) salvo en T6 y T7, que son las que lo piden.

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

**0.4 IPs y red** 👤 LOS TRES, 🟦 Git Bash:

```bash
sed -i -e 's/^N1_HOST=.*/N1_HOST=10.22.146.112/' -e 's/^N2_HOST=.*/N2_HOST=10.22.146.113/' -e 's/^N3_HOST=.*/N3_HOST=10.22.146.114/' devops/deployment/cluster.env
grep _HOST devops/deployment/cluster.env        # las 3 IPs
ping -n 2 10.22.146.112; ping -n 2 10.22.146.113; ping -n 2 10.22.146.114   # los tres responden
```

**0.5 Hora** 👤 LOS TRES a la vez (uno dice "ya"), 🟦 Git Bash: `date +%T`. La diferencia entre los tres tiene que ser de 2 segundos como mucho.

**0.6 Compilar** 👤 LOS TRES, 🟦 Git Bash (tarda varios minutos):

```bash
mvn clean verify                     # tiene que acabar en BUILD SUCCESS
./devops/builds/build-images.sh
```

Si `build-images` falla con `invalid file request ... .jar` (pasa por OneDrive), ejecutad esto y repetid `build-images`:

```bash
for f in $(find . -path '*/target/*.jar'); do cp "$f" "$f.tmp" && rm "$f" && mv "$f.tmp" "$f"; done
```

**0.7 Datos del ordenador** (para el informe) 👤 LOS TRES, 🟦 Git Bash:

```bash
mkdir -p benchmarks/results/hosts
{ hostname; echo "cpus: $NUMBER_OF_PROCESSORS"; systeminfo | grep -a -i -E "physical memory|memoria f"; docker --version; java -version 2>&1; } > benchmarks/results/hosts/host-$NODO.txt
```

**0.8 Servidor de ficheros** 👤 **AIMAR y AMADO**. Abrid una **segunda** ventana de Git Bash en `stage_3`, escribid esto y **dejadla abierta toda la sesión**. Sirve para que Pablo se lleve vuestros ficheros:

```bash
java -m jdk.httpserver -b 0.0.0.0 -p 8000 -d "$(pwd -W)/benchmarks/results"
```

---

## 1. Arrancar el Diseño A 🎥

👤 LOS TRES, 🟦 Git Bash: `export RUN=${DIA}_design-a_3nodes_r1`

| Orden | Quién | Comando 🟦 | Hay que esperar a... |
|---|---|---|---|
| 1 | PABLO | `./devops/deployment/node-up.sh a n1` | la última línea `Logs: docker logs ...` |
| 2 | AIMAR y AMADO (después de Pablo) | `./devops/deployment/node-up.sh a $NODO` | la última línea `Logs: ...` |
| 3 | PABLO | abrir en el navegador **http://10.22.146.112:8500** | que en *Services* salgan `crawler`, `indexer` y `search` con **3 instancias en verde** |

Si falta un nodo en Consul: en ese ordenador, `docker ps` (todos `Up`): si no aparece, mirad sus logs. Desde n1 se comprueba con `curl http://10.22.146.113:7001/health` (la IP del que falta).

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

## 4. Funciones para recoger ficheros (una vez)

Cada prueba deja ficheros en los tres ordenadores. En vez de copiarlos a mano, se define una vez:

👤 AIMAR y AMADO, en su Git Bash de comandos:

```bash
entregar() { ./devops/evidence/collect-logs.sh $RUN $NODO; [ -f benchmarks/results/$RUN/chaos-events.csv ] && cp benchmarks/results/$RUN/chaos-events.csv benchmarks/results/$RUN/chaos-events-$NODO.csv; true; }
```

👤 PABLO, en la V1:

```bash
recoger() { ./devops/evidence/collect-logs.sh $RUN n1; for n in 2 3; do ip=10.22.146.11$((n+1)); for f in logs-n$n.log chaos-events-n$n.csv join-n$n.txt; do curl -fsS -o benchmarks/results/$RUN/$f http://$ip:8000/$RUN/$f 2>/dev/null || rm -f benchmarks/results/$RUN/$f; done; done; ls benchmarks/results/$RUN; }
```

Al final de cada prueba: primero Aimar y Amado escriben `entregar`, luego Pablo `recoger`. Si se cierra
un Git Bash, hay que volver a pegar la función.

**Antes de cada prueba, Pablo comprueba sus dos ventanas:** `echo $RUN` en la V1 y en la V2 tiene que
dar lo mismo. Si la V2 no tiene `RUN`, la sonda escribe en `benchmarks/results/<fecha>_chaos/` y
después `Propagation` no encuentra el fichero. Los comandos de la sonda se niegan a arrancar sin
`RUN` (`haz el export RUN en esta ventana`).

## 5. Pruebas, Diseño A

Las cuatro pruebas que pide el enunciado, una detrás de otra. Cada una empieza con su `export RUN`,
que escriben **LOS TRES** (Pablo en V1 **y** V2). V1 = comandos de Pablo, V2 = sonda de Pablo.

### A.1 Entra un worker nuevo y luego sale (§3.3)

0. 👤 PABLO, solo si quedó un `benchmarks/results/route-search.csv` suelto de un intento anterior (no es de esta prueba): `mkdir -p benchmarks/results/_descartado && mv benchmarks/results/route-search.csv benchmarks/results/_descartado/`
1. 👤 LOS TRES, y PABLO **en la V1 y en la V2**: `export RUN=${DIA}_design-a_3nodes_join_r2` (`r2` porque el primer intento, `r1`, salió mal y no se reutiliza)
2. 👤 PABLO, V2: `java devops/evidence/RouteProbe.java search "http://10.22.146.112/api/search?q=whale" ${RUN:?haz el export RUN en esta ventana}` (se queda escribiendo líneas). A los 5 s, en la V1: `wc -l benchmarks/results/$RUN/route-search.csv` tiene que existir y crecer; si no, parad y avisad antes de seguir.
3. 👤 AMADO: `mkdir -p benchmarks/results/$RUN; date +%s%3N | tee benchmarks/results/$RUN/join-n3.txt; WORKER_ROLES=search ./devops/deployment/node-up.sh a n3 2`
4. Esperad **30 s**. En Consul aparece una 4.ª instancia de `search` (`n3-w2`).
5. 👤 AMADO: `./devops/chaos/chaos.sh stop a n3 worker 2 $RUN`
6. Esperad **20 s**. 👤 PABLO, V2: `Ctrl+C`.
7. 👤 AMADO: `./devops/deployment/node-down.sh a n3 2` y después `entregar`
8. 👤 AIMAR: `entregar`
9. 👤 PABLO, V1: `recoger` y después `java devops/evidence/Propagation.java benchmarks/results/$RUN search`

### A.2 Cae un worker de búsqueda y vuelve (§3.3)

1. 👤 LOS TRES, y PABLO **en la V1 y en la V2**: `export RUN=${DIA}_design-a_3nodes_search_r1`
2. 👤 PABLO, V2: `java devops/evidence/RouteProbe.java search "http://10.22.146.112/api/search?q=whale" ${RUN:?haz el export RUN en esta ventana}`
3. 👤 AIMAR: `./devops/chaos/chaos.sh crash a n2 worker 1 $RUN`
4. Esperad **20 s**. Consul pone la búsqueda de n2 en rojo.
5. 👤 AIMAR: `./devops/chaos/chaos.sh recover a n2 worker 1 $RUN`
6. Esperad **30 s**. 👤 PABLO, V2: `Ctrl+C`.
7. 👤 AIMAR y AMADO: `entregar`
8. 👤 PABLO, V1: `recoger` y después `java devops/evidence/Propagation.java benchmarks/results/$RUN search`

### A.3 Cae un nodo en mitad de una carga (§5.1) 🎥

Necesita el clúster vacío.

1. 👤 LOS TRES: `REMOVE_DATA=1 ./devops/deployment/node-down.sh a $NODO`
2. 👤 PABLO: `./devops/deployment/node-up.sh a n1`. Cuando acabe, 👤 AIMAR y AMADO: `./devops/deployment/node-up.sh a $NODO`. En Consul, todo en verde.
3. 👤 LOS TRES, y PABLO **en la V1 y en la V2**: `export RUN=${DIA}_design-a_3nodes_node-during-load_r1`
4. 👤 PABLO, V2: `./devops/chaos/probe.sh search "http://10.22.146.112/api/search?q=whale" ${RUN:?haz el export RUN en esta ventana} & sleep 2; tail -f benchmarks/results/$RUN/probe-search.csv`
5. 👤 PABLO, V1: `SEARCH_URL=http://10.22.146.112/api ./devops/deployment/load-corpus.sh 2>&1 | tee benchmarks/results/$RUN/load.txt`
6. 👤 AIMAR, cuando Pablo diga "ya" (cuando lleve unos 5 libros): `./devops/chaos/chaos.sh crash a n2 node 1 $RUN` y después `docker ps -a` (todo `Exited`)
7. 👤 PABLO, V1, cuando la carga acabe (`Done: ...`), con n2 todavía caído: `./devops/chaos/verify.sh during $RUN`
8. 👤 AIMAR: `./devops/chaos/chaos.sh recover a n2 node 1 $RUN`
9. Esperad **60 s**. 👤 PABLO, V2: `Ctrl+C` y después `kill %1`
10. 👤 PABLO, V1: `./devops/chaos/verify.sh after $RUN` → `INTACT`
11. 👤 AIMAR y AMADO: `entregar`. 👤 PABLO, V1: `recoger`

Lo esperado: la sonda sigue en `200`, Consul pone n2 en rojo y en `after` no hay ningún libro `LOST`.
Si la carga acaba en `Only X of 20 books`, se apunta en `notes.md`, se repite el mismo `load-corpus`
después del paso 8 y luego el paso 10.

### A.4 Caen dos nodos a la vez (§5.1, prueba límite)

El clúster ya tiene los 20 libros de la prueba anterior.

1. 👤 LOS TRES, y PABLO **en la V1 y en la V2**: `export RUN=${DIA}_design-a_3nodes_two-nodes_r1`
2. 👤 PABLO, V1: `./devops/chaos/verify.sh before $RUN` → `INTACT`
3. 👤 PABLO, V2: `./devops/chaos/probe.sh search "http://10.22.146.112/api/search?q=whale" ${RUN:?haz el export RUN en esta ventana} & sleep 2; tail -f benchmarks/results/$RUN/probe-search.csv`
4. 👤 AIMAR y AMADO a la vez ("3, 2, 1, ya"): `./devops/chaos/chaos.sh crash a $NODO node 1 $RUN`
5. Esperad **60 s**. 👤 PABLO, V1: `./devops/chaos/verify.sh during $RUN`
6. 👤 AIMAR y AMADO: `./devops/chaos/chaos.sh recover a $NODO node 1 $RUN`
7. Esperad **60 s**. 👤 PABLO, V2: `Ctrl+C` y después `kill %1`
8. 👤 PABLO, V1: `./devops/chaos/verify.sh after $RUN`
9. 👤 AIMAR y AMADO: `entregar`. 👤 PABLO, V1: `recoger`

Es una prueba **límite**: con 3 nodos solo queda uno, así que se esperan fallos y se apuntan en `notes.md`.

## 6. Cambiar al Diseño B 🎥

1. 👤 LOS TRES: `REMOVE_DATA=1 ./devops/deployment/node-down.sh a $NODO`
2. 👤 PABLO: `./devops/deployment/node-up.sh b n1`. Cuando acabe, 👤 AIMAR y AMADO: `./devops/deployment/node-up.sh b $NODO`.
3. 👤 PABLO: Consul con los 3 nodos en verde (🎥, es el despliegue de B para el vídeo).
4. 👤 LOS TRES, y PABLO **en la V1 y en la V2**: `export RUN=${DIA}_design-b_3nodes_r1`
5. 👤 PABLO, V1: cargar los 20 libros por los 3 crawlers:

```bash
G=http://10.22.146.112/api
SEARCH_URL=$G CRAWLER_URL=http://10.22.146.112:7001 ./devops/deployment/load-corpus.sh /tmp/libros-1
SEARCH_URL=$G CRAWLER_URL=http://10.22.146.113:7001 ./devops/deployment/load-corpus.sh /tmp/libros-2
SEARCH_URL=$G CRAWLER_URL=http://10.22.146.114:7001 ./devops/deployment/load-corpus.sh /tmp/libros-3
curl -s $G/search/filters | grep -o '"total_books":[0-9]*'     # 20
```

6. 👤 PABLO, V1: `./devops/chaos/verify.sh before $RUN` → `INTACT`
7. **Matriz nodo × tarea del Diseño B** (el enunciado la pide por worker, y la de la sección 3 es solo del A). Repetid los pasos de la **sección 3** con este `RUN`: 👤 LOS TRES `collect-logs`, 👤 PABLO receta **R** y `TaskMatrix`. En la tabla, **cada nodo** tiene que tener `ingest`, `index` y `search`.

## 7. Pruebas, Diseño B

Las cuatro pruebas que pide el enunciado, una detrás de otra. Cada una empieza con su `export RUN`,
que escriben **LOS TRES** (Pablo en V1 **y** V2). V1 = comandos de Pablo, V2 = sonda de Pablo.

### B.1 Entra un worker nuevo y luego sale (§3.3)

1. 👤 LOS TRES, y PABLO **en la V1 y en la V2**: `export RUN=${DIA}_design-b_3nodes_join_r1`
2. 👤 PABLO, V2: `java devops/evidence/RouteProbe.java search "http://10.22.146.112/api/search?q=whale" ${RUN:?haz el export RUN en esta ventana}` (se queda escribiendo líneas)
3. 👤 AMADO: `mkdir -p benchmarks/results/$RUN; date +%s%3N | tee benchmarks/results/$RUN/join-n3.txt; WORKER_ROLES=search ./devops/deployment/node-up.sh b n3 2`
4. Esperad **30 s**. En Consul aparece una 4.ª instancia de `search` (`n3-w2`).
5. 👤 AMADO: `./devops/chaos/chaos.sh stop b n3 worker 2 $RUN`
6. Esperad **20 s**. 👤 PABLO, V2: `Ctrl+C`.
7. 👤 AMADO: `./devops/deployment/node-down.sh b n3 2` y después `entregar`
8. 👤 AIMAR: `entregar`
9. 👤 PABLO, V1: `recoger` y después `java devops/evidence/Propagation.java benchmarks/results/$RUN search`

### B.2 Cae un worker de búsqueda y vuelve (§3.3)

1. 👤 LOS TRES, y PABLO **en la V1 y en la V2**: `export RUN=${DIA}_design-b_3nodes_search_r1`
2. 👤 PABLO, V2: `java devops/evidence/RouteProbe.java search "http://10.22.146.112/api/search?q=whale" ${RUN:?haz el export RUN en esta ventana}`
3. 👤 AIMAR: `./devops/chaos/chaos.sh crash b n2 worker 1 $RUN`
4. Esperad **20 s**. Consul pone la búsqueda de n2 en rojo.
5. 👤 AIMAR: `./devops/chaos/chaos.sh recover b n2 worker 1 $RUN`
6. Esperad **30 s**. 👤 PABLO, V2: `Ctrl+C`.
7. 👤 AIMAR y AMADO: `entregar`
8. 👤 PABLO, V1: `recoger` y después `java devops/evidence/Propagation.java benchmarks/results/$RUN search`

### B.3 Cae un nodo en mitad de una carga (§5.1)

Necesita el clúster vacío.

1. 👤 LOS TRES: `REMOVE_DATA=1 ./devops/deployment/node-down.sh b $NODO`
2. 👤 PABLO: `./devops/deployment/node-up.sh b n1`. Cuando acabe, 👤 AIMAR y AMADO: `./devops/deployment/node-up.sh b $NODO`. En Consul, todo en verde.
3. 👤 LOS TRES, y PABLO **en la V1 y en la V2**: `export RUN=${DIA}_design-b_3nodes_node-during-load_r1`
4. 👤 PABLO, V2: `./devops/chaos/probe.sh search "http://10.22.146.112/api/search?q=whale" ${RUN:?haz el export RUN en esta ventana} & sleep 2; tail -f benchmarks/results/$RUN/probe-search.csv`
5. 👤 PABLO, V1: `SEARCH_URL=http://10.22.146.112/api ./devops/deployment/load-corpus.sh 2>&1 | tee benchmarks/results/$RUN/load.txt`
6. 👤 AIMAR, cuando Pablo diga "ya" (cuando lleve unos 5 libros): `./devops/chaos/chaos.sh crash b n2 node 1 $RUN` y después `docker ps -a` (todo `Exited`)
7. 👤 PABLO, V1, cuando la carga acabe (`Done: ...`), con n2 todavía caído: `./devops/chaos/verify.sh during $RUN`
8. 👤 AIMAR: `./devops/chaos/chaos.sh recover b n2 node 1 $RUN`
9. Esperad **60 s**. 👤 PABLO, V2: `Ctrl+C` y después `kill %1`
10. 👤 PABLO, V1: `./devops/chaos/verify.sh after $RUN` → `INTACT`
11. 👤 AIMAR y AMADO: `entregar`. 👤 PABLO, V1: `recoger`

Lo esperado: la sonda sigue en `200`, Consul pone n2 en rojo y en `after` no hay ningún libro `LOST`.
Si la carga acaba en `Only X of 20 books`, se apunta en `notes.md`, se repite el mismo `load-corpus`
después del paso 8 y luego el paso 10.

**Evidencia de Hazelcast (Diseño B, §3.2 del enunciado).** Los indexers son los miembros del clúster Hazelcast y cada línea `Members {size:N` de sus logs dice cuántos hay. 👤 PABLO, V1, después de `recoger`:

```bash
grep -H "Members {size" benchmarks/results/$RUN/logs-*.log | tee benchmarks/results/$RUN/hazelcast-members.txt
```

Lo esperado: `size:3` al principio, `size:2` tras caer n2 y otra vez `size:3` después del `recover`. Apuntad en `notes.md` qué miembro (nodo) cayó y cuánto tardó en volver a `size:3`; esa es la prueba del rebalanceo de particiones y copias.

### B.4 Caen dos nodos a la vez (§5.1, prueba límite)

El clúster ya tiene los 20 libros de la prueba anterior.

1. 👤 LOS TRES, y PABLO **en la V1 y en la V2**: `export RUN=${DIA}_design-b_3nodes_two-nodes_r1`
2. 👤 PABLO, V1: `./devops/chaos/verify.sh before $RUN` → `INTACT`
3. 👤 PABLO, V2: `./devops/chaos/probe.sh search "http://10.22.146.112/api/search?q=whale" ${RUN:?haz el export RUN en esta ventana} & sleep 2; tail -f benchmarks/results/$RUN/probe-search.csv`
4. 👤 AIMAR y AMADO a la vez ("3, 2, 1, ya"): `./devops/chaos/chaos.sh crash b $NODO node 1 $RUN`
5. Esperad **60 s**. 👤 PABLO, V1: `./devops/chaos/verify.sh during $RUN`
6. 👤 AIMAR y AMADO: `./devops/chaos/chaos.sh recover b $NODO node 1 $RUN`
7. Esperad **60 s**. 👤 PABLO, V2: `Ctrl+C` y después `kill %1`
8. 👤 PABLO, V1: `./devops/chaos/verify.sh after $RUN`
9. 👤 AIMAR y AMADO: `entregar`. 👤 PABLO, V1: `recoger`

Es una prueba **límite**: con 3 nodos solo queda uno, así que se esperan fallos y se apuntan en `notes.md`.

**Evidencia de Hazelcast (Diseño B, §3.2 del enunciado).** Los indexers son los miembros del clúster Hazelcast y cada línea `Members {size:N` de sus logs dice cuántos hay. 👤 PABLO, V1, después de `recoger`:

```bash
grep -H "Members {size" benchmarks/results/$RUN/logs-*.log | tee benchmarks/results/$RUN/hazelcast-members.txt
```

Lo esperado: `size:3` al principio, `size:1` con los dos nodos caídos y de nuevo `size:3` tras el `recover`. Apuntad en `notes.md` qué miembro (nodo) cayó y cuánto tardó en volver a `size:3`; esa es la prueba del rebalanceo de particiones y copias.

## 8. Guardar los resultados de las pruebas en GitHub (PABLO)

1. 👤 PABLO, V1, 🟦: se trae los datos de los ordenadores de Aimar y Amado (paso 0.7), con los servidores
   de ficheros del paso 0.8 todavía abiertos:

```bash
for n in 2 3; do
  curl -fsS -o benchmarks/results/hosts/host-n$n.txt http://10.22.146.11$((n+1)):8000/hosts/host-n$n.txt
done
ls benchmarks/results/hosts                          # host-n1.txt, host-n2.txt y host-n3.txt
```

2. Todo va a una rama nueva desde `main`. `cluster.env` se queda con las IPs (las necesita el benchmark) y no se sube: solo se añade `benchmarks/results`. Los logs se añaden con `-f` porque el `.gitignore` excluye
   los `*.log`: antes de añadirlos, abrid uno y comprobad que solo tiene la salida de los servicios.
   👤 PABLO, V1, 🟦:

```bash
git checkout main
git pull origin main
git checkout -b test/lab-runs-$DIA
git add benchmarks/results
git add -f benchmarks/results/*/logs-*.log
git status --short | head -30                       # solo ficheros de benchmarks/results
git commit -m "test(chaos): design A and B fault runs of $DIA"
git push -u origin test/lab-runs-$DIA
```

3. Abrid la PR con el enlace que escribe el `push`.

## 9. Benchmark A/B (PABLO lanza, no se graba)

Cada `run-pair.sh` tarda unos 20 min y arranca sus nodos desde cero. **Una ronda** son las cuatro configuraciones (unos 80 min). El informe pide tres repeticiones: haced la ronda 1 y, si hay tiempo, la 2 y la 3.

### 9.0 Antes de empezar (una sola vez)

El paso 9.2 borra los contenedores de los dos diseños, y con ellos sus logs. Por eso, **antes**:

1. 👤 LOS TRES: comprobad que `echo $DIA` da `20261211` (la misma fecha en los tres) y volved a guardar los datos de vuestro ordenador, esta vez con la RAM (el primer intento la perdió por un `grep` que trataba `systeminfo` como binario):

```bash
mkdir -p benchmarks/results/hosts
{ hostname; echo "cpus: $NUMBER_OF_PROCESSORS"; systeminfo | grep -a -i -E "physical memory|memoria f"; docker --version; java -version 2>&1; } > benchmarks/results/hosts/host-$NODO.txt
cat benchmarks/results/hosts/host-$NODO.txt        # tiene que salir una línea de memoria física
```

2. 👤 PABLO, V1: se pasa a la rama de resultados (la de la sección 8; hoy es `test/lab-runs-20261211-final`):

```bash
git fetch origin
git checkout test/lab-runs-20261211-final
git pull origin test/lab-runs-20261211-final
```

3. **Solo si el Diseño A del A.3 repetido (`..._design-a_3nodes_node-during-load_r2`) sigue levantado** (`docker ps` enseña `ts-a-...`), se guardan sus logs. Si ya está apagado, saltad este paso.
   - 👤 AIMAR:

```bash
export RUN=20261211_design-a_3nodes_node-during-load_r2
mkdir -p benchmarks/results/$RUN
./devops/evidence/collect-logs.sh $RUN $NODO
cp benchmarks/results/<el RUN que tenías al hacer el crash de n2>/chaos-events.csv benchmarks/results/$RUN/chaos-events-$NODO.csv
```

   - 👤 AMADO:

```bash
export RUN=20261211_design-a_3nodes_node-during-load_r2
mkdir -p benchmarks/results/$RUN
./devops/evidence/collect-logs.sh $RUN $NODO
```

   - 👤 PABLO, V1, cuando Aimar y Amado hayan acabado (sus servidores de ficheros del 0.8 siguen abiertos; si cerró su Git Bash, que pegue otra vez la función `recoger` de la sección 4):

```bash
export RUN=20261211_design-a_3nodes_node-during-load_r2
recoger
git add benchmarks/results
git add -f benchmarks/results/$RUN/logs-*.log
git commit -m "test(chaos): logs and chaos events of design A node-during-load r2"
git push origin test/lab-runs-20261211-final
```

4. 👤 PABLO, V1, trae los datos de los ordenadores de Aimar y Amado y los sube (los servidores de ficheros del 0.8 siguen abiertos):

```bash
for n in 2 3; do curl -fsS -o benchmarks/results/hosts/host-n$n.txt http://10.22.146.11$((n+1)):8000/hosts/host-n$n.txt; done
cat benchmarks/results/hosts/host-n*.txt | grep -i -E "memory|memoria"      # tres líneas de RAM
git add benchmarks/results/hosts
git commit -m "test(bench): host files with the RAM line"
git push origin test/lab-runs-20261211-final
```

### 9.1 Preparación

1. 👤 PABLO, **ventana nueva (V3) que no se cierra** en toda la sesión: el espejo de libros (el primero tarda unos minutos) y la dirección con la que lo ven los workers:

```bash
export MIRROR_URL=http://10.22.146.112:8080
java -jar benchmarks/cluster/target/cluster-bench.jar mirror fetch --books samples/bench-books.txt --dir ~/bench-mirror
java -jar benchmarks/cluster/target/cluster-bench.jar mirror serve --dir ~/bench-mirror --port 8080
```

Si Windows pregunta si permite a Java acceder a la red, **permitidlo** (redes privadas y públicas): sin eso Aimar y Amado no podrán descargar los libros del espejo. Para comprobarlo, desde n2 o n3: `curl -sI http://10.22.146.112:8080/cache/epub/84/pg84.txt | head -1` tiene que dar `200` (si el libro 84 no está en `bench-books.txt`, probad con otro id de ese fichero).

2. 👤 PABLO, V1: el mismo `export` antes de lanzar nada (el script lo imprime en los comandos de los demás):

```bash
export MIRROR_URL=http://10.22.146.112:8080
```

3. 👤 LOS TRES: los servidores de ficheros del 0.8 (Aimar y Amado) siguen abiertos. Nodos vacíos, con los dos diseños y los dos workers:

```bash
for d in a b; do for w in 2 1; do REMOVE_DATA=1 ./devops/deployment/node-down.sh $d $NODO $w; done; done
docker ps        # no tiene que salir ningún contenedor ts-...
```

### 9.2 Una prueba (se repite para cada configuración)

👤 PABLO, V1, lanza la configuración (`R` es el número de ronda: 1, 2 o 3):

```bash
./benchmarks/cluster/run-pair.sh <config> R
```

1. El script escribe líneas `n1: ...`, `n2: ...`, `n3: ...` (los `node-up` y `monitor-up` de cada nodo). **Cada uno pega las suyas sin el `n1:`**.
2. Cuando a todos les salga `Logs: ...`, 👤 PABLO pulsa **Enter**. El script mide solo.
3. Cuando acabe, cada uno pega sus líneas de `monitor-down` y `node-down`, y 👤 PABLO pulsa **Enter**.
4. Lo mismo con el otro diseño (en las rondas pares empieza por B). Al final tiene que decir **EQUIVALENT**.
5. 👤 PABLO, V1, trae los recursos de n2 y n3 de **los dos** runs de la configuración (los ids `AAAAMMDD-HHMM_design-?_<config>_rR` los escribió el script; esto lo hace de golpe para toda la ronda actual):

```bash
for RUN in $(cd benchmarks/results && ls -d 20??????-????_design-*_rR); do
  for n in 2 3; do ip=10.22.146.11$((n+1)); for f in resources-n$n.csv resources-summary-n$n.csv; do
    curl -fsS -o benchmarks/results/$RUN/$f http://$ip:8000/$RUN/$f || echo "falta $RUN/$f"
  done; done
done
```

Si sale `falta ...`, ese nodo no ha guardado el fichero: que lo ejecute otra vez o avisad.

### 9.3 Orden

| Ronda | Comandos de 👤 PABLO, en este orden | Quién arranca nodos |
|---|---|---|
| **1** | `./benchmarks/cluster/run-pair.sh 1node 1` | Solo Pablo |
| | `./benchmarks/cluster/run-pair.sh 2nodes 1` | Pablo y Aimar |
| | `./benchmarks/cluster/run-pair.sh 3nodes 1` | Los tres |
| | `./benchmarks/cluster/run-pair.sh 3nodes-2w 1` | Los tres, dos `node-up` cada uno (workers 1 y 2) |
| **2** | los mismos con `2` al final (empiezan por B) | igual |
| **3** | los mismos con `3` al final | igual |
| M6 | `./benchmarks/cluster/run-growing.sh 3nodes 1` (solo si queda tiempo) | Los tres |

Al terminar **cada ronda** (no esperéis al final), 👤 PABLO, V1, sube los resultados:

```bash
git add benchmarks/results
git add -f benchmarks/results/*/logs-*.log 2>/dev/null
git commit -m "test(bench): paired design A/B runs r1 of $DIA"      # cambiad r1 por la ronda
git push origin test/lab-runs-20261211-final
```

Cuando todo esté subido, 👤 PABLO abre la PR con el enlace que escribe el `push` (sección 8, paso 3). Amado tiene que cambiar después `documents/report/benchmark.md` al número de repeticiones que se hayan hecho.

### 9.4 Si algo falla

| Problema | Qué hacer |
|---|---|
| `Already ingested, start from an empty cluster` | El paso 9.1.3 en los tres y se relanza la configuración |
| El script se queda esperando instancias | A alguien le falta un `node-up`: Consul en `http://10.22.146.112:8500` |
| Los crawlers no descargan libros | La ventana V3 del espejo de Pablo está cerrada, o falta el `export MIRROR_URL` en la V1 |
| `falta .../resources-n2.csv` | Ese nodo no pegó `monitor-down`/`node-down`, o su servidor de ficheros (0.8) está cerrado |

## 10. Recoger

1. 👤 LOS TRES, 🟦: `./devops/deployment/node-down.sh b $NODO`
2. 👤 AIMAR y AMADO: en la ventana del servidor de ficheros, `Ctrl+C`.

---

## 11. Guion del vídeo (4–7 min, máximo 10; YouTube oculto)

Título: `[Stage 3] Search Engine Project – TheScratchers (ULPGC)`. Mientras se graba: la sonda y Consul a la vez en la pantalla de Pablo, decid en voz alta el nombre del `RUN` y quitad las esperas al editar.

| Tiempo | Qué se ve | Sección | Habla |
|---|---|---|---|
| 0:00–2:00 | Los tres ordenadores, `node-up` y Consul con los servicios en 3 nodos (A y B) | 1 y 6 | Aimar |
| 2:00–4:30 | Carga por los 3 crawlers, búsquedas por el gateway, matriz nodo × tarea | 2 y 3 | Amado / Aimar |
| 4:30–6:30 | A.3: carga en marcha, n2 cae (`docker ps -a` en el de Aimar), Consul en rojo, búsquedas que siguen respondiendo, `during`, `recover`, `after` `INTACT` | 5, A.3 | Pablo |
| 6:30–7:00 | Qué diseño recomendamos y por qué (con los números de M5) | — | Los tres |

---

## Si algo falla

| Problema | Qué hacer |
|---|---|
| `build-images`: `invalid file request ... .jar` | El bucle `for f in ...` del 0.6 y repetirlo |
| `node-up`: `Timed out waiting for ...` | `docker logs ts-a-$NODO-w1-worker-1 2>&1 \| tail -30` y enseñádselo a Aimar |
| Un nodo no sale en Consul | Ese nodo: `docker ps`. Desde n1: `curl http://<IP>:7001/health`. Si no responde, `docker logs ts-a-$NODO-w1-worker-1 2>&1 \| tail -30` en ese nodo |
| `load-corpus`: `Only X of 20 books` | Comprobad que Consul está todo en verde y repetid el mismo comando (los libros ya cargados salen `already_available`) |
| `verify.sh before` no da `INTACT` | Reinicio (paso 1 y 2 de A.3) y volved a cargar los libros |
| `chaos.sh`: `No container ...` | Lo estáis ejecutando en el ordenador equivocado, o con `a`/`b` cambiado |
| Se cerró un Git Bash | Repetid el 0.1 (`cd` a `stage_3` y los `export`), la función de la sección 4 y el `export RUN=...` de la prueba |
