# Benchmark A/B en el laboratorio (guía rápida)

Documento interno del equipo. El detalle está en [`../README.md`](../README.md).

| Nodo | Ordenador de | IP |
|---|---|---|
| `n1` | Pablo | `10.22.146.112` |
| `n2` | Aimar | `10.22.146.113` |
| `n3` | Amado | `10.22.146.114` |

Todo en Git Bash dentro de `stage_3`, con el paso 0 del runbook hecho (código, IPs, compilar,
imágenes) y `export NODO=n1` (o `n2`, `n3`) en cada ordenador.

## Antes, una sola vez

1. **LOS TRES**, en PowerShell como administrador (abre el puerto del espejo):

   ```powershell
   New-NetFirewallRule -DisplayName "TheScratchers mirror" -Direction Inbound -Action Allow -Protocol TCP -LocalPort 8080
   ```

2. **AIMAR y AMADO**: el servidor de ficheros, en una ventana que no se cierra (si ya está del
   runbook, no hace falta):

   ```bash
   jwebserver -b 0.0.0.0 -p 8000 -d "$(pwd -W)/benchmarks/results"
   ```

3. **PABLO**: el espejo de libros, en una ventana que no se cierra. El primero descarga 300 libros
   (unos minutos); el segundo se queda en marcha:

   ```bash
   java -jar benchmarks/cluster/target/cluster-bench.jar mirror fetch --books samples/bench-books.txt --dir ~/bench-mirror
   java -jar benchmarks/cluster/target/cluster-bench.jar mirror serve --dir ~/bench-mirror --port 8080
   ```

4. **LOS TRES**: el nodo vacío, también el worker 2 (si se hizo la prueba T2 del runbook, n3 tiene
   un worker 2 con su índice viejo y `3nodes-2w` empezaría con él):

   ```bash
   for d in a b; do for w in 2 1; do REMOVE_DATA=1 ./devops/deployment/node-down.sh $d $NODO $w; done; done
   ```

## Cada prueba

**PABLO** la lanza en otra ventana, por ejemplo:

```bash
./benchmarks/cluster/run-pair.sh 3nodes 1
```

1. El script escribe una línea por nodo (`n1: ...`, `n2: ...`, `n3: ...`). **Cada uno copia la suya
   sin el `n1:` del principio** y la pega en su Git Bash: una de `node-up` y otra de `monitor-up`.
2. Cuando a los tres os salga la última línea `Logs: ...`, **PABLO pulsa Enter**. Mide solo (unos 10
   minutos).
3. Escribe las líneas de `monitor-down` y `node-down`: cada uno ejecuta las suyas y **PABLO pulsa
   Enter**.
4. Se repite todo con el otro diseño.
5. Al final tiene que decir **EQUIVALENT**.
6. **PABLO** se trae los recursos de n2 y n3, una vez por cada `run ...` que escribió el script (uno
   de A y otro de B):

   ```bash
   export RUN=<id que escribió el script>
   for n in 2 3; do ip=10.22.146.11$((n+1)); for f in resources-n$n.csv resources-summary-n$n.csv; do curl -fsS -o benchmarks/results/$RUN/$f http://$ip:8000/$RUN/$f; done; done
   ```

   En `2nodes` solo hay de n2; en `1node`, nada.

## Orden

El método del informe (`documents/report/benchmark.md`) pide **tres repeticiones** de cada
configuración, alternando el orden de los diseños: el último número del comando es la repetición
(`1` y `3`: A y luego B; `2`: B y luego A, lo hace el script solo). Se hace primero la repetición 1 de
todas las configuraciones, luego la 2 y luego la 3: así, si se acaba el tiempo, cada configuración
tiene al menos una. Lo que no se llegue a hacer se cambia después en `benchmark.md`.

| Ronda | Comandos (PABLO), en este orden | Quién arranca nodos |
|---|---|---|
| r1 | `run-pair.sh 1node 1`, `run-pair.sh 2nodes 1`, `run-pair.sh 3nodes 1`, `run-pair.sh 3nodes-2w 1` | `1node`: solo Pablo. `2nodes`: Pablo y Aimar. `3nodes`: los tres. `3nodes-2w`: los tres, **dos** `node-up` cada uno (workers 1 y 2) |
| r2 | los mismos cuatro con `2` al final | Igual |
| r3 | los mismos cuatro con `3` al final | Igual |
| M6 | `run-growing.sh 3nodes 1` | Los tres. Solo si queda tiempo: 8 arranques y paradas |

Todos los comandos empiezan por `./benchmarks/cluster/`. Cada `run-pair.sh` tarda unos 20 minutos
(los dos diseños), así que cada ronda son unos 80.

Las líneas de `node-up` que escribe el script llevan `CLUSTER_NODES`: con él, Consul espera solo a los
nodos de esa configuración. Se copian tal cual.

## Si algo falla

| Problema | Qué hacer |
|---|---|
| `Already ingested, start from an empty cluster` | Algún nodo no estaba vacío: paso 4 de "Antes" y se relanza |
| Se queda esperando instancias | A alguien le falta un `node-up`: mirad Consul en `http://10.22.146.112:8500` |
| Los crawlers no descargan | La ventana del espejo de Pablo está cerrada o falta el puerto 8080 (paso 1). Desde n2: `curl -sI http://10.22.146.112:8080/` tiene que responder |

Los resultados quedan en `benchmarks/results/<id>/` del ordenador de Pablo y se suben al final con la
sección 6 del runbook.
