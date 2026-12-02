-- SceneMind AI V2: global procedural asset catalog (seeded, not project-scoped).
-- Dimensions are width x height x depth in meters (see docs/scene-schema.md).
-- Geometry is generated procedurally in-app; no third-party model files.
-- License on every row: Procedural (SceneMind, CC0).
CREATE TABLE asset_catalog (
  id VARCHAR(100) PRIMARY KEY,
  name VARCHAR(200) NOT NULL,
  category VARCHAR(100) NOT NULL,
  description TEXT NOT NULL,
  tags TEXT NOT NULL,
  width_m DOUBLE PRECISION NOT NULL CHECK (width_m > 0),
  height_m DOUBLE PRECISION NOT NULL CHECK (height_m > 0),
  depth_m DOUBLE PRECISION NOT NULL CHECK (depth_m > 0),
  thumbnail_ref VARCHAR(500) NOT NULL,
  pivot_convention VARCHAR(100) NOT NULL,
  license VARCHAR(200) NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_asset_catalog_category ON asset_catalog(category);

INSERT INTO asset_catalog (id, name, category, description, tags, width_m, height_m, depth_m, thumbnail_ref, pivot_convention, license) VALUES
('sofa', 'Sofa', 'Living', 'Three-seat sofa with fabric upholstery.', 'seating,living-room,fabric,three-seat', 2.0, 0.85, 0.9, 'procedural:sofa', 'center', 'Procedural (SceneMind, CC0)'),
('armchair', 'Armchair', 'Living', 'Single-seat upholstered armchair.', 'seating,living-room,fabric,single-seat', 0.85, 0.95, 0.85, 'procedural:armchair', 'center', 'Procedural (SceneMind, CC0)'),
('coffee-table', 'Coffee Table', 'Living', 'Low rectangular coffee table.', 'table,living-room,wood,low', 1.2, 0.45, 0.6, 'procedural:coffee-table', 'center', 'Procedural (SceneMind, CC0)'),
('dining-table', 'Dining Table', 'Dining', 'Rectangular dining table seating six.', 'table,dining-room,wood,six-seat', 1.8, 0.75, 0.9, 'procedural:dining-table', 'center', 'Procedural (SceneMind, CC0)'),
('dining-chair', 'Dining Chair', 'Dining', 'Straight-backed dining chair.', 'seating,dining-room,wood,single-seat', 0.45, 0.9, 0.5, 'procedural:dining-chair', 'center', 'Procedural (SceneMind, CC0)'),
('office-desk', 'Office Desk', 'Office', 'Rectangular office desk with a flat worktop.', 'table,office,work,wood', 1.6, 0.75, 0.8, 'procedural:office-desk', 'center', 'Procedural (SceneMind, CC0)'),
('office-chair', 'Office Chair', 'Office', 'Adjustable office chair on casters.', 'seating,office,adjustable,casters', 0.6, 1.1, 0.6, 'procedural:office-chair', 'center', 'Procedural (SceneMind, CC0)'),
('television', 'Television', 'Living', 'Flat-screen television.', 'screen,living-room,electronics,wall-mountable', 1.25, 0.75, 0.08, 'procedural:television', 'center', 'Procedural (SceneMind, CC0)'),
('bookshelf', 'Bookshelf', 'Office', 'Tall open bookshelf with shelves.', 'storage,office,wood,shelving', 1.0, 2.0, 0.35, 'procedural:bookshelf', 'center', 'Procedural (SceneMind, CC0)'),
('bed', 'Bed', 'Bedroom', 'Double bed with mattress and headboard.', 'sleeping,bedroom,fabric,double', 2.0, 0.6, 1.6, 'procedural:bed', 'center', 'Procedural (SceneMind, CC0)'),
('floor-lamp', 'Floor Lamp', 'Lighting', 'Tall standing floor lamp.', 'lighting,living-room,standing,ambient', 0.4, 1.6, 0.4, 'procedural:floor-lamp', 'center', 'Procedural (SceneMind, CC0)'),
('indoor-plant', 'Indoor Plant', 'Decor', 'Potted indoor plant.', 'decor,plant,pot,green', 0.5, 1.0, 0.5, 'procedural:indoor-plant', 'center', 'Procedural (SceneMind, CC0)'),
('window', 'Window', 'Architecture', 'Rectangular window opening for a wall.', 'architecture,opening,glass,wall', 1.2, 1.4, 0.1, 'procedural:window', 'center', 'Procedural (SceneMind, CC0)'),
('door', 'Door', 'Architecture', 'Single interior door.', 'architecture,opening,door,wall', 0.9, 2.1, 0.08, 'procedural:door', 'center', 'Procedural (SceneMind, CC0)'),
('cabinet', 'Cabinet', 'Storage', 'Tall storage cabinet with doors.', 'storage,wood,doors,shelving', 1.2, 1.8, 0.5, 'procedural:cabinet', 'center', 'Procedural (SceneMind, CC0)');
