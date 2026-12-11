# Benchmark A/B en el laboratorio (guía rápida)

Documento interno del equipo. Detalle en [`../README.md`](../README.md).

Nodos: `n1` Pablo (`10.22.146.112`), `n2` Aimar (`10.22.146.113`), `n3` Amado (`10.22.146.114`).
Todo en Git Bash dentro de `stage_3`, con el paso 0 del runbook hecho y `export NODO=n1` (o `n2`, `n3`).

## Antes, una vez

1. **AIMAR y AMADO**: el servidor de ficheros del runbook (paso 0.8), abierto toda la sesión.
2. **PABLO**: el espejo de libros, en una ventana que no se cierra (el primero tarda unos minutos):

   ```bash
   java -jar benchmarks/cluster/target/cluster-bench.jar mirror fetch --books samples/bench-books.txt --dir ~/bench-mirror
   java -jar benchmarks/cluster/target/cluster-bench.jar mirror serve --dir ~/bench-mirror --port 8080
   ```

3. **LOS TRES**: el nodo vacío (los dos diseños y los dos workers):

   ```bash
   for d in a b; do for w in 2 1; do REMOVE_DATA=1 ./devops/deployment/node-down.sh $d $NODO $w; done; done
   ```

## Cada prueba

**PABLO** la lanza en otra ventana, por ejemplo `./benchmarks/cluster/run-pair.sh 1node 1`.

1. El script escribe líneas `n1: ...`, `n2: ...`, `n3: ...`. **Cada uno pega las suyas sin el `n1:`**
   (`node-up` y `monitor-up`).
2. Cuando a todos les salga `Logs: ...`, **PABLO pulsa Enter**. Mide solo.
3. Cada uno pega sus líneas de `monitor-down` y `node-down`, y **PABLO pulsa Enter**.
4. Se repite con el otro diseño. Al final tiene que decir **EQUIVALENT**.
5. **PABLO** se trae los recursos de n2 y n3, una vez por cada `run ...` que escribió el script:

   ```bash
   export RUN=<id que escribió el script>
   for n in 2 3; do ip=10.22.146.11$((n+1)); for f in resources-n$n.csv resources-summary-n$n.csv; do curl -fsS -o benchmarks/results/$RUN/$f http://$ip:8000/$RUN/$f; done; done
   ```

## Orden

Primero la ronda 1 de las cuatro configuraciones, luego la 2 y luego la 3 (el informe pide tres
repeticiones). Cada `run-pair.sh` tarda unos 20 minutos.

| Ronda | Comandos (PABLO), en este orden |
|---|---|
| r1 | `run-pair.sh 1node 1`, `run-pair.sh 2nodes 1`, `run-pair.sh 3nodes 1`, `run-pair.sh 3nodes-2w 1` |
| r2 | los mismos con `2` al final |
| r3 | los mismos con `3` al final |
| M6 | `run-growing.sh 3nodes 1`, solo si queda tiempo |

Todos empiezan por `./benchmarks/cluster/`. En `1node` solo arranca Pablo; en `2nodes`, Pablo y Aimar;
en `3nodes-2w`, cada uno pega dos `node-up` (workers 1 y 2).

## Si algo falla

| Problema | Qué hacer |
|---|---|
| `Already ingested, start from an empty cluster` | Paso 3 de "Antes" en los tres y se relanza |
| Se queda esperando instancias | A alguien le falta un `node-up`: mirad Consul en `http://10.22.146.112:8500` |
| Los crawlers no descargan | La ventana del espejo de Pablo está cerrada |
