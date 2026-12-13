
#### 1node (A: 3 runs, B: 3 runs)

| Measure | Unit | A median [min-max] | B median [min-max] | B/A (median of pairs) |
|---|---|---|---|---|
| Ingestion and indexing | books/s | 7.02 [6.81-7.68] | 10.6 [7.90-10.8] | 1.51x |
| Search during indexing, 8 clients | req/s | 4587 [4426-4793] | 1541 [1424-1676] | 0.32x |
| Search during indexing, 8 clients, p95 | ms | 2.79 [2.65-2.91] | 12.3 [10.4-12.9] | 4.61x |
| Search at rest, 1 client, p95 | ms | 2.02 [2.00-2.23] | 3.19 [3.09-3.25] | 1.53x |
| Search at rest, 8 clients | req/s | 4741 [4489-4794] | 921 [918-923] | 0.19x |
| Search at rest, 8 clients, p95 | ms | 2.34 [2.32-2.46] | 12.9 [12.7-12.9] | 5.53x |
| Search at rest, 32 clients | req/s | 8059 [7700-8307] | 963 [955-975] | 0.12x |
| Search at rest, 32 clients, mean | ms | 3.97 [3.85-4.15] | 33.2 [32.8-33.5] | 8.43x |
| Search at rest, 32 clients, p95 | ms | 7.02 [6.89-7.35] | 40.6 [39.6-40.8] | 5.65x |
| Search at rest, 32 clients, max | ms | 46.4 [33.7-67.5] | 58.2 [56.6-64.9] | 1.26x |
| Search errors (all levels) | requests | 0.00 [0.00-0.00] | 0.00 [0.00-0.00] | - |
| Freshness, p50 | ms | 72.0 [71.0-75.0] | 2.00 [2.00-2.00] | 0.03x |
| Freshness, max | ms | 166 [165-168] | 5.00 [5.00-13.0] | 0.03x |
| Memory of the workers, peak sum | MB | 1228 [1146-1280] | 1572 [1499-1640] | 1.28x |
| Memory of all containers, peak sum | MB | 1637 [1551-1700] | 1980 [1942-2051] | 1.21x |

- r1 A: `20261213-1558_design-a_1node_r1`
- r1 B: `20261213-1603_design-b_1node_r1`
- r2 B: `20261213-1631_design-b_1node_r2`
- r2 A: `20261213-1637_design-a_1node_r2`
- r3 A: `20261213-1702_design-a_1node_r3`
- r3 B: `20261213-1707_design-b_1node_r3`

#### 1node-2w (A: 3 runs, B: 3 runs)

| Measure | Unit | A median [min-max] | B median [min-max] | B/A (median of pairs) |
|---|---|---|---|---|
| Ingestion and indexing | books/s | 10.2 [7.45-11.1] | 10.5 [10.5-10.5] | 1.03x |
| Search during indexing, 8 clients | req/s | 3465 [3462-3674] | 663 [660-711] | 0.19x |
| Search during indexing, 8 clients, p95 | ms | 4.07 [3.82-4.09] | 37.0 [35.7-38.5] | 9.06x |
| Search at rest, 1 client, p95 | ms | 2.26 [2.02-2.26] | 2.66 [2.60-2.72] | 1.21x |
| Search at rest, 8 clients | req/s | 4421 [4415-4659] | 2610 [2596-2624] | 0.59x |
| Search at rest, 8 clients, p95 | ms | 2.51 [2.39-2.53] | 4.91 [4.85-4.94] | 1.94x |
| Search at rest, 32 clients | req/s | 7816 [7328-7876] | 5208 [5133-5272] | 0.67x |
| Search at rest, 32 clients, mean | ms | 4.09 [4.06-4.37] | 6.14 [6.07-6.23] | 1.48x |
| Search at rest, 32 clients, p95 | ms | 7.64 [7.29-8.46] | 10.1 [10.1-10.5] | 1.32x |
| Search at rest, 32 clients, max | ms | 37.4 [25.4-38.8] | 31.4 [25.0-35.9] | 0.84x |
| Search errors (all levels) | requests | 0.00 [0.00-0.00] | 0.00 [0.00-0.00] | - |
| Freshness, p50 | ms | 95.0 [74.0-102] | 2.00 [2.00-2.00] | 0.02x |
| Freshness, max | ms | 163 [163-286] | 5.00 [4.00-6.00] | 0.02x |
| Memory of the workers, peak sum | MB | 2234 [2196-2378] | 4015 [3992-4202] | 1.79x |
| Memory of all containers, peak sum | MB | 2650 [2614-2794] | 4434 [4431-4619] | 1.67x |

- r1 A: `20261213-1610_design-a_1node-2w_r1`
- r1 B: `20261213-1615_design-b_1node-2w_r1`
- r2 B: `20261213-1642_design-b_1node-2w_r2`
- r2 A: `20261213-1647_design-a_1node-2w_r2`
- r3 A: `20261213-1712_design-a_1node-2w_r3`
- r3 B: `20261213-1717_design-b_1node-2w_r3`

#### 1node-3w (A: 3 runs, B: 3 runs)

| Measure | Unit | A median [min-max] | B median [min-max] | B/A (median of pairs) |
|---|---|---|---|---|
| Ingestion and indexing | books/s | 8.39 [7.88-13.1] | 11.0 [11.0-11.6] | 1.31x |
| Search during indexing, 8 clients | req/s | 3032 [2622-3861] | 433 [391-509] | 0.13x |
| Search during indexing, 8 clients, p95 | ms | 5.33 [3.86-6.49] | 68.1 [60.3-72.2] | 13.5x |
| Search at rest, 1 client, p95 | ms | 2.25 [2.21-2.32] | 2.79 [2.69-2.97] | 1.20x |
| Search at rest, 8 clients | req/s | 4201 [4140-4299] | 2729 [2716-2904] | 0.66x |
| Search at rest, 8 clients, p95 | ms | 2.68 [2.57-2.70] | 4.52 [4.18-4.54] | 1.68x |
| Search at rest, 32 clients | req/s | 7322 [6681-7464] | 4900 [4829-5039] | 0.67x |
| Search at rest, 32 clients, mean | ms | 4.37 [4.28-4.79] | 6.53 [6.35-6.62] | 1.49x |
| Search at rest, 32 clients, p95 | ms | 8.40 [7.65-8.71] | 10.9 [10.9-11.0] | 1.30x |
| Search at rest, 32 clients, max | ms | 38.1 [29.1-52.1] | 39.4 [27.3-43.8] | 0.84x |
| Search errors (all levels) | requests | 0.00 [0.00-0.00] | 0.00 [0.00-0.00] | - |
| Freshness, p50 | ms | 109 [108-116] | 2.00 [2.00-3.00] | 0.02x |
| Freshness, max | ms | 232 [219-270] | 5.00 [4.00-6.00] | 0.02x |
| Memory of the workers, peak sum | MB | 3415 [3307-3545] | 5428 [5365-5495] | 1.57x |
| Memory of all containers, peak sum | MB | 3834 [3728-3961] | 5839 [5802-5911] | 1.51x |

- r1 A: `20261213-1620_design-a_1node-3w_r1`
- r1 B: `20261213-1625_design-b_1node-3w_r1`
- r2 B: `20261213-1652_design-b_1node-3w_r2`
- r2 A: `20261213-1657_design-a_1node-3w_r2`
- r3 A: `20261213-1722_design-a_1node-3w_r3`
- r3 B: `20261213-1728_design-b_1node-3w_r3`
