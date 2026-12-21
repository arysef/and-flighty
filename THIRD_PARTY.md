# Data and software credits

Airframe is an independent personal prototype. It does not include Flighty's application code, artwork, account credentials, capture files or user history. Flighty and airline names identify the services and carriers.

## Included assets and protocol

- The selective Protocol Buffers projection in `app/src/main/proto/flight.proto` uses field definitions from [swiftyspiffy/flighty-mcp, revision cf2fe3704](https://github.com/swiftyspiffy/flighty-mcp/blob/cf2fe370414fc84067f17a91d80a11bbd498e2de/src/flighty_mcp/data/schema.json). Copyright 2026 Cole Jelinek, [MIT license](app/src/main/assets/flighty-mcp.LICENSE). This license covers the open-source project. It does not grant a Flighty service session.
- The [airline artwork inventory](AIRLINES.md) identifies the original files and trademark notes. The [Apache 2.0 license](app/src/main/assets/airline-tails.LICENSE) applies to the covered artwork.

- Aircraft in Passport, annual pages and flight detail are original stylized side elevations. Type codes choose approximate profiles. Illustrated windows, exits, paint, branding and proportions can differ from the actual aircraft. The reusable tail artwork is credited above. No manufacturer drawing is embedded. Visual references include [Airbus A321neo](https://www.aircraft.airbus.com/en/aircraft/a320-family/a321neo), [Airbus A380](https://www.aircraft.airbus.com/sites/default/files/2025-12/AC_A380_20251201.pdf#page=35), [Boeing 737](https://www.boeing.com/content/dam/boeing/boeingdotcom/commercial/airports/acaps/737NG_REV_B.pdf#page=19), [777](https://www.boeing.com/Commercial/777), [747-8](https://www.boeing.com/Commercial/747-8), [ATR 72](https://www.atr-aircraft.com/wp-content/uploads/2020/07/Factsheets_-_ATR_72-600.pdf#page=1), [Embraer E175](https://www.embraer.com/media/o3sjzbwl/e175_spec.pdf#page=2) and [CRJ](https://mhirj.com/en/products-and-services/crj-series).
- Passport medallions use 256 converted square flags from [flag-icons 7.9.0](https://github.com/lipis/flag-icons/tree/v7.9.0) by Panayiotis Lipiridis, under the [MIT license](app/src/main/assets/flag-icons.LICENSE). [prepare_flags.py](tools/prepare_flags.py) verifies the pinned package and rasterizes the flags offline.

## Geographic data

- [airportsdata 20250909](https://pypi.org/project/airportsdata/20250909/) supplied 7,859 IATA records. Copyright Mike Borsetti and contributors, with data from mwgg. See the [MIT license](app/src/main/assets/airportsdata.LICENSE). Another 6,917 four-letter records passed position, country, time zone and uniqueness checks against [OurAirports](https://ourairports.com/data/). The December 18, 2026 public-domain exports also provided 10,661 runway segments at 7,709 airports. Codes and closures change. The offline list does not establish live coverage.
- The offline diagrams include 216 airports. Their [buildings](https://www.arcgis.com/home/item.html?id=7bca2c0cf31f43b89601433eda009312), [aprons](https://www.arcgis.com/home/item.html?id=e74412cf6a2345eb9974fa21b6faa225) and [taxiways](https://www.arcgis.com/home/item.html?id=d1c02f9f3f7144af8ead3aca44961c59) come from the Federal Aviation Administration, Air Traffic Organization, Mission Support Services, Aeronautical Information Services. The FAA catalog listed the edition effective October 29 through December 24, 2026. Only unambiguous matches are included. The outlines are rounded. Use them for passenger orientation only. Follow airline instructions and signs. See the [FAA data disclaimer](https://adds-faa.opendata.arcgis.com/pages/adds-data-disclaimer). The diagram cannot determine an assigned gate.
- The globe uses resized NASA Earth Observatory imagery from [Blue Marble Next Generation](https://science.nasa.gov/earth/earth-observatory/blue-marble-next-generation/base-topography-bathymetry/) and [Earth at Night](https://science.nasa.gov/earth/earth-observatory/earth-at-night/maps/). Credit for [Black Marble](https://science.nasa.gov/svs/black-marble-2016/) includes Joshua Stevens and the NASA team using Suomi NPP VIIRS. Lighting and geographic overlays are computed separately.
- The offline regional satellite layer uses the July 2004 full-resolution Blue Marble Next Generation mosaic with topography and bathymetry, courtesy of NASA Earth Observatory. The eight originals cover the whole Earth. The Android package divides them into 10,368 WebP images of 600 × 600 pixels. This is historical scenery. It cannot establish cloud cover, current snow, airport layout or a precise aircraft position.
- [prepare_map_names.py](tools/prepare_map_names.py) builds `map-names.tsv` from [Natural Earth](https://www.naturalearthdata.com/about/terms-of-use/) at 1:10 million scale. The 2,048 regional titles and 805 water names are bundled with the app. The script lists the source versions and rebuild command.
- Offline geography uses public-domain [Natural Earth](https://www.naturalearthdata.com/about/terms-of-use/) boundaries, relief, roads, water and settlements. The globe has 1,251 place labels. The regional map combines 7,325 Natural Earth settlements with 142,467 additional settlements from [GeoNames cities500](https://www.geonames.org/export/) under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The December 19, 2026 GeoNames subset was filtered, deduplicated, rounded and tiled. See [prepare_regions.py](tools/prepare_regions.py) for the source list and transformations.

### Offline terminals and gates

[Dallas Love Field](https://www.dallas-lovefield.com/passenger-services/faqs) has one passenger terminal with 20 gates. Airframe matches Terminal 1 to the single building labeled Gates 1–20 or the unnamed building on its bundled map. A gate still needs a unique match in the selected data source.

The [separate passenger database](app/src/main/assets/terminals.tsv) contains © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) data and is available here under the [Open Database License 1.0](https://opendatacommons.org/licenses/odbl/1-0/). It uses the airport directory listed above to group public geometry by airport. It has no user or Flighty records. Airport screens credit this source when it is drawn. The account map takes precedence as a whole if it has terminals. The app never contacts Overpass.

The 19 December 2026 extracts from [Overpass](https://overpass-api.de/) contain [passenger gates](https://wiki.openstreetmap.org/wiki/Tag:aeroway%3Dgate) at 13:36:08 UTC and [terminal building geometry](https://wiki.openstreetmap.org/wiki/Tag:aeroway%3Dterminal) at 13:39:15 UTC. Use the following two independent Overpass QL queries to obtain corresponding JSON input files for a refresh. The live database changes continuously.

```
[out:json][timeout:120];node["aeroway"="gate"]["ref"];out;
```

```
[out:json][timeout:150];(way["aeroway"="terminal"];relation["aeroway"="terminal"];);out body geom;
```

After building the airport directory, run `python tools/prepare_terminals.py gates.json terminals.json` in an isolated environment with Shapely 2.0.7 and NumPy 1.26.4. See [the builder](tools/prepare_terminals.py) for filtering, distance thresholds, grouping, simplification and encoding. Coordinates use offsets in millionths of a degree from the stored reference point. Each tab-separated row starts with the airport code, longitude and latitude. Each subsequent field contains a name, outline rings and gate list separated by vertical bars.

| File | SHA-256 for this edition |
| --- | --- |
| Source gate nodes | `d02720c1527d35b0b8041fcd00d11d198f8c7391160d78eda00e56d9aa4e9944` |
| Source terminal outlines | `99e97c94d955c1fc4cde566a96d119e04013639886742276f1e8c4915ef57af5` |
| Bundled terminals.tsv | `f07d385ada679fed886cf2c1430cecceb99031313afe0949ba1ddcc286e073c1` |

The file covers 5,172 airports. Of these, 5,164 have a building outline and 864 have one or more gate points. The 18,028 points include duplicates and gates with no confirmed terminal. A pin requires a unique match and a matching terminal when one was supplied. These positions are approximate, buildings change, and gates can close. Confirm a flight’s assignment with the airline or airport.

### Aircraft stands

The [aircraft positions file](app/src/main/assets/stands.tsv) contains © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright) data under the [Open Database License 1.0](https://opendatacommons.org/licenses/odbl/1-0/). It stores two parking lines at Los Angeles Terminal 4, [43](https://www.openstreetmap.org/way/1526838611) and [45](https://www.openstreetmap.org/way/1526838610). The [airport directory](https://www.flylax.com/media/4881) was used to cross-check references. Coordinates come from OpenStreetMap alone. A [parking position](https://wiki.openstreetmap.org/wiki/Tag:aeroway%3Dparking_position) describes an aircraft stand. The app draws a dashed line with a stand label when the assigned number lacks a mapped passenger gate. The line cannot locate a boarding door or a walking destination.

The data timestamp is 2026-12-19 16:54:21 UTC. The following Overpass query returns the required geometry. The builder ignores optional edit metadata. Use `python tools/prepare_stands.py lax-parking.json` with the terminal environment above. [The script](tools/prepare_stands.py) checks references, terminal adjacency and line length. A different geometry or a new mapping needs review. The SHA-256 of this edition is `c7362d310ed82a2dea7ab23ff9d0f7366a2cb7fab9075093984e9f022d82a685`.

```
[out:json][timeout:40];
(
  node["aeroway"="parking_position"]["ref"~"^4"](33.926,-118.449,33.963,-118.369);
  way["aeroway"="parking_position"]["ref"~"^4"](33.926,-118.449,33.963,-118.369);
  way["aeroway"="terminal"]["ref"="4"](33.926,-118.449,33.963,-118.369);
);
out geom;
```

## Rebuilding the included data

[airport_index.py](tools/airport_index.py) creates a byte offset index for each of `terminals.tsv` and `runways.tsv`. Both builders refresh their own index. If a table is replaced by hand, run `python tools/airport_index.py` to refresh both before packaging. The APK stores the tables uncompressed for direct access. The terminal index has the same license as the terminal data.

Normal builds use the included files. For a refresh, use a virtual environment and the same version of airportsdata.

- `tools/prepare_assets.py` regenerates the two offline assets using an isolated Python installation of airportsdata 20250909 and a folder of Natural Earth GeoJSON named `land.geojson`, `lakes.geojson`, `borders.geojson` and `states.geojson`. They correspond to `ne_50m_land`, `ne_50m_lakes`, `ne_50m_admin_0_boundary_lines_land` and `ne_50m_admin_1_states_provinces_lines` in the [Natural Earth vector collection](https://github.com/nvkelso/natural-earth-vector/tree/master/geojson). Normal builds use the included files.
- Run [extend_airports.py](tools/extend_airports.py) after preparing the base files, then [prepare_runways.py](tools/prepare_runways.py) with the same OurAirports export directory. [prepare_fields.py](tools/prepare_fields.py) checks all three FAA editions before writing the diagram file. [prepare_places.py](tools/prepare_places.py) builds the globe labels.
- The license texts for airportsdata and flighty-mcp are also accessible under About Airframe. The example CSV and sample journeys were created for testing.

### Regional imagery and road labels

**EOxCloudless – [https://cloudless.eox.at](https://cloudless.eox.at/) by [EOX IT Services GmbH](https://eox.at/) (Contains modified Copernicus Sentinel data 2025)**. [EOX Maps](https://maps.eox.at/) serves the 2025 satellite mosaic. Airframe reprojects and blends this imagery with locally stored roads and borders. The imagery is available for noncommercial use under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). See the [EOX license summary](https://cloudless.eox.at/documentation/license) for attribution and commercial licensing.

Airframe loads satellite imagery over Wi-Fi and cellular data by default. EOX receives the requested map area and the network IP address. Requests omit flight IDs, account details and the phone’s GPS location. Turn off **Detailed online maps** in **Map layers** or **Flight map** preferences to use the bundled map. The separate **US airport aerial photos** switch controls USGS imagery.

Download the eight NASA July 2004 source JPEGs from the [topography and bathymetry collection](https://science.nasa.gov/earth/earth-observatory/blue-marble-next-generation/base-topography-bathymetry/). Use the [A1 file](https://assets.science.nasa.gov/content/dam/science/esd/eo/images/bmng/bmng-topography-bathymetry/july/world.topo.bathy.200407.3x21600x21600.A1.jpg) and the corresponding B1, C1, D1, A2, B2, C2 and D2 files. With the dependencies listed in [prepare_surface.py](tools/prepare_surface.py), run `python3 tools/prepare_surface.py path/to/july app/src/main/assets/surface.afi`. The builder checks the SHA-256 and dimensions of each source. The included file has 75,286,654 bytes and SHA-256 `8869bbc1dbff2b099e619f1ac500ef236b7fffd1d94092b2c9511a60ffbb5bb5`. Other WebP encoders can change the packed bytes.

Run `python3 tools/prepare_regions.py path/to/natural-earth-and-geonames app/src/main/assets/regions.afm` to rebuild regional vectors. The AFM2 version keeps short route numbers where the Natural Earth road record supplies one. A label alone does not establish a road's jurisdiction or driving conditions.

## Optional filed routes

[FlightAware AeroAPI](https://www.flightaware.com/commercial/aeroapi/) uses per-query pricing. A lookup may incur charges even when the route cannot be displayed. The [v4 specification](https://static.flightaware.com/rsrc/aeroapi/aeroapi-openapi.yml) describes limitations for routes outside the continental US. Filing time and availability vary. Airframe does not know whether Flighty uses the same data source.

- Only **Load route** sends a request. The app makes one flight lookup and, upon an unambiguous match, one request for that FlightAware flight ID’s route. Neither is automatically retried. A later attempt is a new lookup.
- FlightAware receives the AeroAPI key, the public operating flight designator, a two-hour UTC window centered on scheduled departure and the network IP address. The trip identity, Flighty credentials, owner, seat, confirmation code and device location stay out of these requests. Airframe does not save the key. Only enter a FlightAware key in the protected field.
- Both airport codes, the operating number and the scheduled departure minute must match. Cancelled, diverted, departed and ambiguous matches are discarded. Missing or unknown fixes, implausible gaps and extreme detours leave the normal route in place. Some valid plans may be filtered out.
- The preview joins successive fixes on the globe. The connecting curves, including the links to the two airports, are interpolated. The track actually flown can differ. The preview has no effect on live positions, times, distance statistics, Passport or account records.

## Optional public reports

[NOAA Aviation Weather Center](https://aviationweather.gov/data/api/) provides METAR and TAF data. [FAA National Airspace System Status](https://nasstatus.faa.gov/) supplies public airport restrictions, ground stops and delay programs. These reports supplement airline information. Account records and gate assignments come from the connected service.

With aerial imagery enabled, US airport views use [USGS Imagery Only](https://basemap.nationalmap.gov/arcgis/rest/services/USGSImageryOnly/MapServer) and can refine a published gate using [USGS and USDA NAIP Plus](https://imagery.nationalmap.gov/arcgis/rest/services/USGSNAIPPlus/ImageServer). The separate HTTP client sends a gridded geographic rectangle. It omits passenger, account, flight and precise device coordinates. The region and network address remain visible to that service. A trip within a day can preload photos for both ends. A camera following the phone requests only an airport overview. Enabling nearby aircraft is a separate choice.

Detailed images load independently of the local airport drawing. An existing photo survives a failed refinement. The app checks for valid 1024 × 1024 JPEGs, caps each download at about 2 MiB and the airport image cache at 28 MiB. Android may evict that cache. A saved image can be old, and a gate can be missing, ambiguous or moved since the survey.

### Local gate photos

Airframe 0.3.30 includes these adapted aerial photographs in the app. The [build script](tools/prepare_gate_surveys.py) records archive names, sources and digests. The script crops each survey to regions around mapped stands, reprojects to Web Mercator, resamples to zoom 19 and compresses to JPEG. The app applies the same display contrast as the federal imagery. The original publishers do not endorse the resulting maps.

- Boston Logan uses [MassGIS 2025 aerial imagery](https://www.mass.gov/info-details/massgis-data-2025-aerial-imagery). Credit to MassGIS (Bureau of Geographic Information), Commonwealth of Massachusetts EOTSS. See the [MassGIS data reuse guidance](https://www.mass.gov/info-details/massgis-frequently-asked-questions).
- JFK and LaGuardia use [2024 true color orthophotography](https://github.com/CityOfNewYork/nyc-geo-metadata/blob/main/Metadata/Metadata_AerialImagery.md), © City of New York, Office of Technology and Innovation. The [city publishes the imagery](https://maps.nyc.gov/tiles/) under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The source files were obtained through [New York State GIS](https://orthos.its.ny.gov/arcgis/rest/services/vector/ortho_indexes/MapServer/5).

The pictures include parked aircraft and the terminal layouts of the survey dates. Airframe draws the assigned gate, OSM geometry and any enabled traffic separately. This layer never sends the device location, flight or account to either imagery publisher.

### Other services

Some drive estimates use [OSRM](https://project-osrm.org/) and © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright). This fallback excludes live traffic.

Optional aircraft observations are © [adsb.lol contributors](https://www.adsb.lol/docs/open-data/api) under the [Open Database License 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Use and redistribution of derived databases are subject to those terms. When enabled, a separate client sends a public commercial callsign or a rounded viewing region to this source. Observations can be delayed or missing. Keeping tracks after landing requires a separate opt-in. The phone reserves up to 480 public requests per UTC day across callsign and area lookups, including failed attempts. This does not reserve service capacity on a shared IP address. A fresh result can serve both the map and the active aircraft. When the assigned flight is taxiing, an open airport map can refresh as frequently as every 20 seconds during the first 300 requests. Each ground trail uses at most ten minutes of recent observations and stays in memory.

Airport traffic can also use recent Flighty arrivals and departures to label aircraft already visible on the map. The app checks both directions and rejects conflicting or stale matches. A derived callsign requires matching registrations on both sides. The display retains no schedule-based positions. An opted-in open map can request the two boards at most about once every ten minutes after a successful match cycle. The traffic layer's own route index is kept in memory. Board pages have their own local cache.

For the in-flight map, [Virtual Radar Server standing data](https://github.com/vradarserver/standing-data) distributed through the [adsb.lol mirror](https://github.com/adsblol/vrs-standing-data) supplies a separate local reference under [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/). [prepare_routes.py](tools/prepare_routes.py) filtered the [19 December 2026 export](https://vrs-standing-data.adsb.lol/routes.csv) to 591,016 unambiguous single-leg records with known airports. The input SHA-256 was `e65b454530be9d6ca146099baa38ab0b9070d1dcdbcb759859fa6f5d8cba397c`. Rebuild with `python3 tools/prepare_routes.py path/to/routes.csv`. No user identifiers, account records or observed positions are in this file. A public callsign, direction, airline and proximity to a listed route can suggest a pairing. They cannot confirm a flight's current schedule or a diversion. These labels are confined to nearby aircraft and marked as likely in the list.

## Libraries

Build and runtime dependencies are pinned in [the project build](build.gradle), [app dependencies](app/build.gradle) and [Gradle wrapper properties](gradle/wrapper/gradle-wrapper.properties). The app uses AndroidX, Jetpack Compose, Material icons, WorkManager, Kotlin, Kotlin serialization, coroutines and OkHttp under their Apache 2.0 licenses, plus the Java Lite runtime for Protocol Buffers under the [protobuf license](https://github.com/protocolbuffers/protobuf/blob/v31.1/LICENSE). The Gradle wrapper is distributed under the [Gradle license](https://github.com/gradle/gradle/blob/v8.11.1/LICENSE). JUnit, Android test libraries and MockWebServer are test dependencies.
